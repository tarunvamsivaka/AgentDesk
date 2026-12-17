package com.agentdesk.knowledge.handler

import android.content.Context
import android.net.Uri
import com.agentdesk.core.common.model.DataProvenance
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Validates, quarantines, and checks magic bytes for incoming shared and imported content.
 *
 * Confused Deputy & Traversal Prevention:
 * - Rejects file:// URIs
 * - Rejects canonical paths inside application private directories (dataDir, databases, shared_prefs, files)
 * - Quarantines content:// into cacheDir/ingest_quarantine/ with a hard 25 MB byte limit
 * - Verifies magic byte headers: PK\x03\x04 (DOCX), %PDF- (PDF), or valid UTF-8 (MD/text)
 */
object IngestSecurityValidator {

    const val MAX_INGEST_BYTES = 25L * 1024L * 1024L // 25 MB
    val DOCX_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
    val PDF_MAGIC = "%PDF-".toByteArray(StandardCharsets.US_ASCII)
    val ELF_MAGIC = byteArrayOf(0x7F, 0x45, 0x4C, 0x46) // \x7fELF

    /**
     * Resolves data provenance for ingested content.
     * External files and shared items are strictly UNTRUSTED_EXTERNAL.
     */
    fun resolveProvenance(isUserAuthored: Boolean = false): DataProvenance {
        return if (isUserAuthored) {
            DataProvenance.TRUSTED_APP_DATA
        } else {
            DataProvenance.UNTRUSTED_EXTERNAL
        }
    }

    /**
     * Checks if a URI is safe to ingest.
     * Rejects file:// URIs, null bytes, and any URI pointing to private app storage.
     */
    fun isUriSafe(context: Context? = null, uri: Uri?): Boolean {
        if (uri == null) return false
        val uriStr = uri.toString()
        if (uriStr.contains("\u0000") || uriStr.contains("%00")) return false
        val scheme = uri.scheme?.lowercase() ?: uriStr.substringBefore(":", "").lowercase()
        val path = uri.path.orEmpty().ifEmpty { uriStr.substringAfter("://", "") }
        return isUriSafeInternal(context, scheme, path)
    }

    fun isUriSafe(uri: Uri?): Boolean = isUriSafe(null, uri)

    fun isUriStringSafe(context: Context? = null, uriString: String?): Boolean {
        if (uriString.isNullOrBlank()) return false
        if (uriString.contains("\u0000") || uriString.contains("%00")) return false
        val scheme = uriString.substringBefore(":", "").lowercase()
        val path = uriString.substringAfter("://", "")
        return isUriSafeInternal(context, scheme, path)
    }

    fun isUriStringSafe(uriString: String?): Boolean = isUriStringSafe(null, uriString)

    private fun isUriSafeInternal(context: Context?, scheme: String, path: String): Boolean {
        // 1. Hard reject file:// schemes
        if (scheme == "file" || scheme.startsWith("file") || path.startsWith("file:", ignoreCase = true)) {
            return false
        }

        // 2. Reject path traversal and null bytes (iteratively decode to catch double-encoded %252e%252e)
        if (path.contains("\u0000") || path.contains("%00")) {
            return false
        }
        var decodedPath = path.replace('\\', '/')
        repeat(3) {
            val next = try {
                java.net.URLDecoder.decode(decodedPath, "UTF-8").replace('\\', '/')
            } catch (_: Exception) {
                decodedPath
            }
            if (next.contains("\u0000")) return false
            if (next == decodedPath) return@repeat
            decodedPath = next
        }
        val canonicalPath = (try {
            File(decodedPath).canonicalPath
        } catch (_: Exception) {
            decodedPath
        }) ?: decodedPath
        val canonicalRawPath = (try {
            File(path).canonicalPath
        } catch (_: Exception) {
            path
        }) ?: path

        val pathsToCheck = listOfNotNull(path, decodedPath, canonicalPath, canonicalRawPath)
        for (p in pathsToCheck) {
            val normalized = p.replace('\\', '/')
            if (normalized.contains("..")) {
                return false
            }
        }

        // 3. Reject access to app's private data directories (confused deputy defense)
        val privateDirs = mutableListOf<String>()
        context?.let { ctx ->
            try {
                ctx.applicationInfo?.dataDir?.let {
                    if (it.isNotBlank()) privateDirs.add(File(it).canonicalPath.lowercase().replace('\\', '/'))
                }
            } catch (_: Exception) {}
            try {
                ctx.filesDir?.canonicalPath?.let { privateDirs.add(it.lowercase().replace('\\', '/')) }
                ctx.filesDir?.parentFile?.canonicalPath?.let { privateDirs.add(it.lowercase().replace('\\', '/')) }
            } catch (_: Exception) {}
            try {
                ctx.getDatabasePath("test.db")?.parentFile?.canonicalPath?.let { privateDirs.add(it.lowercase().replace('\\', '/')) }
            } catch (_: Exception) {}
            try {
                ctx.noBackupFilesDir?.canonicalPath?.let { privateDirs.add(it.lowercase().replace('\\', '/')) }
            } catch (_: Exception) {}
        }

        for (p in pathsToCheck) {
            val lower = p.lowercase().replace('\\', '/')
            for (dir in privateDirs) {
                if (lower.startsWith(dir) || lower.contains(dir)) {
                    return false
                }
            }
            if (lower.contains("/data/data/") ||
                lower.contains("/data/user/") ||
                lower.contains("/databases") ||
                lower.contains("/shared_prefs") ||
                lower.contains("/app_webview") ||
                lower.contains("/no_backup") ||
                lower.contains("databases/") ||
                lower.contains("shared_prefs/")
            ) {
                return false
            }
        }

        return true
    }

    /**
     * Quarantines stream payload from URI into cacheDir/ingest_quarantine/ with a 25 MB limit,
     * and validates magic bytes before consumption.
     */
    fun quarantineAndValidate(context: Context, uri: Uri, mimeType: String? = null): File? {
        if (!isUriSafe(context, uri)) {
            return null
        }

        val quarantineDir = File(context.cacheDir, "ingest_quarantine").apply { mkdirs() }
        val tempFile = File.createTempFile("quarantine_", ".tmp", quarantineDir)

        return try {
            var totalBytes = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var read = input.read(buffer)
                    while (read != -1) {
                        totalBytes += read
                        if (totalBytes > MAX_INGEST_BYTES) {
                            tempFile.delete()
                            return null
                        }
                        output.write(buffer, 0, read)
                        read = input.read(buffer)
                    }
                }
            } ?: run {
                tempFile.delete()
                return null
            }

            if (!verifyMagicBytes(tempFile, mimeType)) {
                tempFile.delete()
                return null
            }

            tempFile
        } catch (_: Exception) {
            tempFile.delete()
            null
        }
    }

    /**
     * Verifies file magic bytes:
     * - DOCX: PK\x03\x04
     * - PDF: %PDF-
     * - Image formats: PNG, JPEG, GIF (for image sharing)
     * - UTF-8: valid UTF-8 text / markdown without binary NUL bytes
     */
    fun verifyMagicBytes(file: File, mimeType: String? = null): Boolean {
        if (!file.exists() || file.length() == 0L) return false
        if (file.length() > MAX_INGEST_BYTES) return false

        val header = ByteArray(8)
        val readBytes = file.inputStream().use { it.read(header) }
        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase()
        if (readBytes < 4) {
            return (normalizedMime == null || normalizedMime.startsWith("text/")) && isValidUtf8(file)
        }

        // Reject binary executable blobs (e.g., ELF \x7fELF)
        if (header[0] == ELF_MAGIC[0] && header[1] == ELF_MAGIC[1] &&
            header[2] == ELF_MAGIC[2] && header[3] == ELF_MAGIC[3]) {
            return false
        }

        val isZipHeader = header[0] == DOCX_MAGIC[0] && header[1] == DOCX_MAGIC[1] &&
            header[2] == DOCX_MAGIC[2] && header[3] == DOCX_MAGIC[3]
        val isPdfHeader = readBytes >= 5 && header.copyOf(5).contentEquals(PDF_MAGIC)
        val isImage = isImageHeader(header, readBytes)

        // Bind magic bytes strictly to declared MIME type when specific
        if (normalizedMime != null && normalizedMime != "*/*" && normalizedMime != "application/octet-stream") {
            return when {
                normalizedMime == "application/pdf" -> isPdfHeader
                normalizedMime == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ->
                    isZipHeader && isLikelyDocxContainer(file)
                normalizedMime.startsWith("image/") -> isImage
                normalizedMime.startsWith("text/") -> isValidUtf8(file)
                else -> isPdfHeader || (isZipHeader && isLikelyDocxContainer(file)) || isImage || isValidUtf8(file)
            }
        }

        if (isPdfHeader) return true
        if (isZipHeader) return isLikelyDocxContainer(file)
        if (isImage) return true
        return isValidUtf8(file)
    }

    private fun isLikelyDocxContainer(file: File): Boolean {
        return try {
            java.util.zip.ZipInputStream(file.inputStream().buffered()).use { zip ->
                var checked = 0
                var entry = zip.nextEntry
                while (entry != null && checked < 64) {
                    val name = entry.name
                    if (name == "word/document.xml" || name == "[Content_Types].xml") {
                        return true
                    }
                    checked++
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Checks if a file size is within the allowed ingestion limit (up to 25 MB).
     */
    fun isFileSizeSafe(file: File): Boolean = file.exists() && file.length() in 1..MAX_INGEST_BYTES

    fun isFileSizeSafe(byteCount: Long): Boolean = byteCount in 1..MAX_INGEST_BYTES

    private fun isImageHeader(header: ByteArray, readBytes: Int): Boolean {
        if (readBytes < 4) return false
        // PNG magic: \x89PNG
        if (header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
            header[2] == 0x4E.toByte() && header[3] == 0x47.toByte()) {
            return true
        }
        // JPEG magic: \xFF\xD8\xFF
        if (header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte()) {
            return true
        }
        // GIF magic: GIF8
        if (header[0] == 0x47.toByte() && header[1] == 0x49.toByte() &&
            header[2] == 0x46.toByte() && header[3] == 0x38.toByte()) {
            return true
        }
        return false
    }

    private fun isValidUtf8(file: File): Boolean {
        return try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            val inBuf = ByteArray(65536)
            val outBuf = java.nio.CharBuffer.allocate(65536)
            var carryLen = 0
            val carry = ByteArray(4)
            file.inputStream().use { stream ->
                while (true) {
                    val read = stream.read(inBuf, carryLen, inBuf.size - carryLen)
                    val total = if (read == -1) carryLen else carryLen + read
                    val endOfInput = (read == -1)
                    if (carryLen > 0) {
                        System.arraycopy(carry, 0, inBuf, 0, carryLen)
                    }
                    for (i in 0 until total) {
                        if (inBuf[i] == 0.toByte()) return false
                    }
                    val byteBuffer = java.nio.ByteBuffer.wrap(inBuf, 0, total)
                    while (true) {
                        outBuf.clear()
                        val res = decoder.decode(byteBuffer, outBuf, endOfInput)
                        if (res.isError) return false
                        if (!res.isOverflow) break
                    }
                    carryLen = byteBuffer.remaining()
                    if (carryLen > 0) {
                        if (endOfInput || carryLen > carry.size) return false
                        byteBuffer.get(carry, 0, carryLen)
                    }
                    if (endOfInput) break
                }
                while (true) {
                    outBuf.clear()
                    val flushRes = decoder.flush(outBuf)
                    if (flushRes.isError) return false
                    if (!flushRes.isOverflow) break
                }
                true
            }
        } catch (_: Exception) {
            false
        }
    }
}
