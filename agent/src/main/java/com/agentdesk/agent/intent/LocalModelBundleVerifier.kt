package com.agentdesk.agent.intent

import android.content.Context
import com.agentdesk.core.device.ResourceGovernor
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class ModelLoadResult(
    val success: Boolean,
    val modelFile: File? = null,
    val sha256: String? = null,
    val errorMessage: String? = null
)

/**
 * Manages local SLM bundle discovery, SAF quarantine staging, cached SHA-256 integrity
 * verification, and open-model license checks for [OnnxLocalSlmProvider].
 */
internal class LocalModelBundleVerifier(
    private val context: Context?,
    private val resourceGovernor: ResourceGovernor,
    private val customModelsDir: File? = null
) {

    private data class CachedChecksum(
        val canonicalPath: String,
        val lastModified: Long,
        val length: Long,
        val expectedSha256: String,
        val verified: Boolean
    )

    private val userSuppliedChecksums = ConcurrentHashMap<String, String>()
    private val validatedLicenses = ConcurrentHashMap.newKeySet<String>()
    private val verifiedChecksumCache = ConcurrentHashMap<String, CachedChecksum>()

    val sha256ComputeCount = AtomicInteger(0)

    fun getModelsDirectory(): File {
        if (customModelsDir != null) return customModelsDir
        val baseDir = context?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: ".", "agentdesk_files")
        return File(baseDir, "models").apply { if (!exists()) mkdirs() }
    }

    fun findLocalModelBundle(): File? {
        val dir = getModelsDirectory()
        if (!dir.exists() || !dir.isDirectory) return null
        val modelFiles = dir.listFiles { file ->
            file.isFile && !file.name.startsWith(".") &&
                SUPPORTED_EXTENSIONS.any { ext -> file.name.endsWith(ext, ignoreCase = true) }
        } ?: emptyArray()
        return modelFiles.firstOrNull()
    }

    fun listLocalModelBundles(): List<File> {
        val dir = getModelsDirectory()
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles { file ->
            file.isFile && !file.name.startsWith(".") &&
                SUPPORTED_EXTENSIONS.any { ext -> file.name.endsWith(ext, ignoreCase = true) }
        }?.toList() ?: emptyList()
    }

    fun hasUserChecksum(fileName: String): Boolean = userSuppliedChecksums.containsKey(fileName)

    fun hasValidatedLicense(fileName: String): Boolean = validatedLicenses.contains(fileName)

    fun calculateSha256(file: File): String {
        sha256ComputeCount.incrementAndGet()
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun registerUserChecksum(fileName: String, sha256: String) {
        userSuppliedChecksums[fileName] = sha256.trim().lowercase()
        verifiedChecksumCache.clear()
    }

    fun registerUserLicenseApproval(fileName: String) {
        validatedLicenses.add(fileName)
    }

    fun verifyChecksum(modelFile: File, userProvidedSha256: String? = null, strict: Boolean = false): Boolean {
        val shaFile = File(modelFile.parentFile, "${modelFile.name}.sha256")
        val expectedHash = userProvidedSha256?.trim()?.lowercase()
            ?: userSuppliedChecksums[modelFile.name]
            ?: if (shaFile.exists()) {
                try {
                    shaFile.readText().trim().lowercase().split(Regex("\\s+")).firstOrNull()
                } catch (_: Exception) {
                    null
                }
            } else null

        if (expectedHash == null) {
            return !strict
        }

        val canonical = try { modelFile.canonicalPath } catch (_: Exception) { modelFile.absolutePath }
        val mod = modelFile.lastModified()
        val len = modelFile.length()
        val cached = verifiedChecksumCache[canonical]
        if (cached != null &&
            cached.lastModified == mod &&
            cached.length == len &&
            cached.expectedSha256 == expectedHash
        ) {
            return cached.verified
        }

        return try {
            val actualHash = calculateSha256(modelFile)
            val matched = expectedHash.equals(actualHash, ignoreCase = true)
            verifiedChecksumCache[canonical] = CachedChecksum(
                canonicalPath = canonical,
                lastModified = mod,
                length = len,
                expectedSha256 = expectedHash,
                verified = matched
            )
            matched
        } catch (_: Exception) {
            verifiedChecksumCache.remove(canonical)
            false
        }
    }

    fun validateLicense(modelFile: File, strict: Boolean = false): Boolean {
        if (validatedLicenses.contains(modelFile.name)) return true
        val licenseFile = File(modelFile.parentFile, "${modelFile.name}.license")
        val altLicenseFile = File(modelFile.parentFile, "LICENSE")
        val target = if (licenseFile.exists()) licenseFile else if (altLicenseFile.exists()) altLicenseFile else null

        if (target == null) {
            return !strict
        }

        return try {
            val content = target.readText().lowercase()
            content.isNotBlank() && VALID_LICENSE_TERMS.any { content.contains(it) }
        } catch (_: Exception) {
            false
        }
    }

    fun loadModelViaSaf(
        sourceStream: InputStream,
        fileName: String,
        expectedSha256: String? = null,
        companionSha256Stream: InputStream? = null,
        companionLicenseStream: InputStream? = null,
        userLicenseAccepted: Boolean = false,
        licenseName: String? = null
    ): ModelLoadResult {
        if (fileName.isBlank() || fileName.contains("..") || fileName.contains("/") || fileName.contains("\\")) {
            return ModelLoadResult(false, errorMessage = "Invalid model filename: path traversal characters rejected")
        }
        val sanitizedName = File(fileName).name
        if (sanitizedName.isBlank()) {
            return ModelLoadResult(false, errorMessage = "Invalid model filename: empty name rejected")
        }

        val hasValidExt = SUPPORTED_EXTENSIONS.any { sanitizedName.endsWith(it, ignoreCase = true) }
        if (!hasValidExt) {
            return ModelLoadResult(false, errorMessage = "Unsupported model format. Supported: ${SUPPORTED_EXTENSIONS.joinToString()}")
        }

        var resolvedLicenseText: String? = null
        if (companionLicenseStream != null) {
            try {
                val licenseContent = companionLicenseStream.bufferedReader().use { it.readText() }
                val lower = licenseContent.lowercase()
                val isValid = licenseContent.isNotBlank() && VALID_LICENSE_TERMS.any { lower.contains(it) }
                if (!isValid) {
                    return ModelLoadResult(false, errorMessage = "License validation failed: companion license file does not contain recognized open/permissive terms")
                }
                resolvedLicenseText = licenseContent
            } catch (e: Exception) {
                return ModelLoadResult(false, errorMessage = "Failed to read companion license: ${e.message}")
            }
        } else if (userLicenseAccepted) {
            resolvedLicenseText = licenseName ?: "User-accepted open model license"
        } else {
            return ModelLoadResult(false, errorMessage = "License validation required: license must be approved or companion .license file provided before loading")
        }

        val targetSha256: String? = when {
            !expectedSha256.isNullOrBlank() -> expectedSha256.trim().lowercase()
            companionSha256Stream != null -> {
                try {
                    companionSha256Stream.bufferedReader().use { it.readText().trim().lowercase().split(Regex("\\s+")).firstOrNull() }
                } catch (e: Exception) {
                    return ModelLoadResult(false, errorMessage = "Failed to read companion .sha256 stream: ${e.message}")
                }
            }
            else -> null
        }

        if (targetSha256.isNullOrBlank()) {
            return ModelLoadResult(false, errorMessage = "SHA-256 verification required: companion .sha256 file or user input hash must be provided before loading")
        }
        if (targetSha256.length != 64 || !targetSha256.all { it in '0'..'9' || it in 'a'..'f' }) {
            return ModelLoadResult(false, errorMessage = "Invalid SHA-256 format: expected 64 hexadecimal characters")
        }

        val targetDir = getModelsDirectory()
        val stagingDir = File(targetDir, ".staging").apply { if (!exists()) mkdirs() }
        val stagingFile = File(stagingDir, "stage_${System.currentTimeMillis()}_$sanitizedName")
        val digest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L

        val maxModelSizeMb = resourceGovernor.currentRamProfile().maxModelSizeMb
        val maxModelBytes = if (maxModelSizeMb > 0) {
            minOf(MAX_MODEL_SIZE_BYTES, maxModelSizeMb.toLong() * 1024L * 1024L)
        } else {
            MAX_MODEL_SIZE_BYTES
        }

        try {
            sourceStream.use { input ->
                stagingFile.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        totalBytes += read
                        if (totalBytes > maxModelBytes) {
                            stagingFile.delete()
                            return ModelLoadResult(
                                false,
                                errorMessage = "Model file exceeds device limit (${maxModelSizeMb} MB)"
                            )
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            }
        } catch (e: Exception) {
            stagingFile.delete()
            return ModelLoadResult(false, errorMessage = "Failed to stream model file: ${e.message}")
        }

        val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualSha256.equals(targetSha256, ignoreCase = true)) {
            stagingFile.delete()
            return ModelLoadResult(
                false,
                errorMessage = "SHA-256 verification mismatch: expected $targetSha256, calculated $actualSha256"
            )
        }

        val finalFile = File(targetDir, sanitizedName)
        if (finalFile.exists()) finalFile.delete()

        val moved = stagingFile.renameTo(finalFile)
        if (!moved) {
            stagingFile.copyTo(finalFile, overwrite = true)
            stagingFile.delete()
        }

        try {
            File(targetDir, "$sanitizedName.sha256").writeText(actualSha256)
        } catch (_: Exception) {}

        try {
            File(targetDir, "$sanitizedName.license").writeText(resolvedLicenseText)
        } catch (_: Exception) {}

        userSuppliedChecksums[sanitizedName] = actualSha256
        validatedLicenses.add(sanitizedName)

        return ModelLoadResult(
            success = true,
            modelFile = finalFile,
            sha256 = actualSha256
        )
    }

    companion object {
        private const val MAX_MODEL_SIZE_BYTES = 4L * 1024L * 1024L * 1024L
        private val SUPPORTED_EXTENSIONS = listOf(".task", ".bin")
        private val VALID_LICENSE_TERMS = listOf(
            "apache", "mit", "bsd", "llama", "gemma", "openrail",
            "permissive", "copyright", "free software", "creative commons"
        )
    }
}
