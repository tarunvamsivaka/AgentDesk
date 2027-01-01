package com.agentdesk.knowledge.parser

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.InflaterInputStream

/**
 * Zero-network, pure-JVM streaming PDF text extractor compatible with Android minSdk 29+.
 *
 * Security & Resource Invariants:
 * - Strict magic-bytes verification: Input stream must begin with "%PDF-".
 * - Stream size limit: Maximum 25 MB (26,214,400 bytes).
 * - Page cap: Maximum 500 pages.
 * - Character extraction cap: 500,000 characters.
 * - Password-protected PDF graceful rejection: Rejects `/Encrypt` without throwing.
 * - Font CMap / ToUnicode decoding for custom font encodings.
 * - Multi-column spatial text ordering.
 * - TJ array operator parsing with kerning-based word boundaries.
 * - Scanned PDF offline OCR fallback descriptor when text density is < 20 chars/page.
 * - Zero external native dependencies, runs purely in JVM RAM buffers.
 */
object PdfTextExtractor {

    const val MAX_STREAM_BYTES = 25L * 1024L * 1024L // 25 MB
    const val MAX_TOTAL_DECOMPRESSED_BYTES = 25L * 1024L * 1024L // 25 MB cumulative cap
    const val MAX_STREAMS = 2_000
    const val MAX_PAGES = 500
    const val MAX_CHARS = 500_000

    private val PDF_MAGIC = "%PDF-".toByteArray(StandardCharsets.US_ASCII)

    /**
     * Extracts plain text from the given PDF input stream.
     * Returns null if stream is invalid, exceeds 25 MB, is password-protected, or is not a valid PDF.
     */
    fun extractText(inputStream: InputStream): String? {
        return try {
            val countingStream = BoundedInputStream(inputStream, MAX_STREAM_BYTES)

            // 1. Verify magic bytes "%PDF-"
            val header = ByteArray(5)
            val readHeader = countingStream.read(header)
            if (readHeader < 5 || !header.contentEquals(PDF_MAGIC)) {
                return null
            }

            // 2. Read remaining stream into memory buffer up to MAX_STREAM_BYTES
            val buffer = ByteArrayOutputStream()
            buffer.write(header)
            val temp = ByteArray(8192)
            var n: Int
            while (countingStream.read(temp).also { n = it } != -1) {
                buffer.write(temp, 0, n)
            }
            val pdfBytes = buffer.toByteArray()

            // Decode ISO-8859-1 view once to avoid 3x heap amplification on 4 GB devices
            val pdfContent = String(pdfBytes, StandardCharsets.ISO_8859_1)

            // 3. Reject password-protected / encrypted PDFs gracefully
            if (isEncryptedContent(pdfContent)) {
                return null
            }

            // 4. Count pages and enforce page cap
            val pageCount = countPagesContent(pdfContent)
            if (pageCount > MAX_PAGES) {
                return null
            }

            // 5. Extract text from content streams using CMap and multi-column ordering
            val extracted = extractStreamsText(pdfBytes, pdfContent)
            val metadata = extractMetadata(pdfBytes)

            // 6. Check for scanned / image-based PDF (< 20 chars/page)
            val trimmedExtracted = extracted.trim()
            val isScannedOrLowText = trimmedExtracted.isBlank() ||
                    (pageCount > 0 && trimmedExtracted.length < pageCount * 20 && containsImageResources(pdfBytes))

            if (isScannedOrLowText) {
                val fallback = buildFallbackDescriptor(pageCount, metadata, trimmedExtracted)
                if (fallback.isNotBlank()) {
                    return if (fallback.length > MAX_CHARS) fallback.substring(0, MAX_CHARS).trim() else fallback
                }
            }

            return if (trimmedExtracted.isBlank()) {
                null
            } else if (trimmedExtracted.length > MAX_CHARS) {
                trimmedExtracted.substring(0, MAX_CHARS).trim()
            } else {
                trimmedExtracted
            }
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Checks if the PDF contains an `/Encrypt` dictionary indicating password protection.
     */
    internal fun isEncrypted(pdfBytes: ByteArray): Boolean =
        isEncryptedContent(String(pdfBytes, StandardCharsets.ISO_8859_1))

    private fun isEncryptedContent(content: String): Boolean {
        val encryptRegex = Regex("""/Encrypt\b""")
        return encryptRegex.containsMatchIn(content)
    }

    /**
     * Estimates page count by searching for "/Type /Page" occurrences (excluding "/Pages").
     */
    internal fun countPages(pdfBytes: ByteArray): Int =
        countPagesContent(String(pdfBytes, StandardCharsets.ISO_8859_1))

    private fun countPagesContent(content: String): Int {
        val pageRegex = Regex("""/Type\s*/Page\b(?!\s*s)""")
        val matches = pageRegex.findAll(content).count()
        return if (matches == 0) 1 else matches
    }

    /**
     * Checks if the PDF contains image xobject references.
     */
    internal fun containsImageResources(pdfBytes: ByteArray): Boolean {
        val content = String(pdfBytes, StandardCharsets.ISO_8859_1)
        return content.contains("/Subtype/Image") ||
                content.contains("/Subtype /Image") ||
                content.contains("/XObject")
    }

    /**
     * Extracts embedded document metadata from the PDF structure.
     */
    internal fun extractMetadata(pdfBytes: ByteArray): Map<String, String> {
        val content = String(pdfBytes, StandardCharsets.ISO_8859_1)
        val metadata = linkedMapOf<String, String>()
        val fields = listOf("Title", "Author", "Subject", "Keywords", "Creator", "Producer", "CreationDate")
        for (field in fields) {
            val literalRegex = Regex("""/$field\s*\(([^)]*)\)""")
            val literalMatch = literalRegex.find(content)
            if (literalMatch != null) {
                val value = PdfCMapDecoder.unescapePdfString(literalMatch.groupValues[1].trim())
                if (value.isNotBlank()) {
                    metadata[field] = value
                    continue
                }
            }
            val hexRegex = Regex("""/$field\s*<([0-9a-fA-F]+)>""")
            val hexMatch = hexRegex.find(content)
            if (hexMatch != null) {
                val value = PdfCMapDecoder.decodeRawHex(hexMatch.groupValues[1]).trim()
                if (value.isNotBlank()) {
                    metadata[field] = value
                }
            }
        }
        return metadata
    }

    /**
     * Generates a clean structured fallback descriptor for scanned or image-based PDF documents.
     */
    internal fun buildFallbackDescriptor(
        pageCount: Int,
        metadata: Map<String, String>,
        sparseText: String = ""
    ): String {
        val sb = StringBuilder()
        sb.append("[Scanned / Image-based PDF Document - $pageCount page(s)]")
        if (metadata.isNotEmpty()) {
            metadata.forEach { (k, v) ->
                sb.append("\n$k: $v")
            }
        }
        if (sparseText.isNotBlank()) {
            sb.append("\nSparse Content: ").append(sparseText)
        }
        return sb.toString().trim()
    }

    /**
     * Parses font CMap / ToUnicode streams and all content streams to extract text.
     */
    private fun extractStreamsText(
        pdfBytes: ByteArray,
        text: String = String(pdfBytes, StandardCharsets.ISO_8859_1)
    ): String {
        val decompressedStreams = mutableListOf<String>()
        var cumulativeDecompressedBytes = 0L
        var streamCount = 0

        var searchIndex = 0
        while (searchIndex < text.length && streamCount < MAX_STREAMS) {
            val streamStartKeyword = text.indexOf("stream", searchIndex)
            if (streamStartKeyword == -1) break

            val dictStart = text.lastIndexOf("<<", streamStartKeyword)
            val isFlate = if (dictStart in searchIndex until streamStartKeyword) {
                val dict = text.substring(dictStart, streamStartKeyword)
                dict.contains("/FlateDecode") || dict.contains("/Fl")
            } else {
                false
            }

            var dataStart = streamStartKeyword + 6
            if (dataStart < text.length && text[dataStart] == '\r') dataStart++
            if (dataStart < text.length && text[dataStart] == '\n') dataStart++

            val streamEndKeyword = text.indexOf("endstream", dataStart)
            if (streamEndKeyword == -1) break

            var dataEnd = streamEndKeyword
            if (dataEnd > dataStart && text[dataEnd - 1] == '\n') dataEnd--
            if (dataEnd > dataStart && text[dataEnd - 1] == '\r') dataEnd--

            if (dataEnd > dataStart) {
                streamCount++
                val remainingBudget = MAX_TOTAL_DECOMPRESSED_BYTES - cumulativeDecompressedBytes
                if (remainingBudget <= 0L) {
                    throw SecurityException("Cumulative PDF decompression budget exceeded")
                }
                val rawStreamBytes = pdfBytes.copyOfRange(dataStart, dataEnd)
                val decompressedBytes = if (isFlate) {
                    decompressFlate(rawStreamBytes, remainingBudget)
                        ?: throw SecurityException("PDF FlateDecode stream exceeded decompression budget")
                } else {
                    if (rawStreamBytes.size.toLong() > remainingBudget) {
                        throw SecurityException("Cumulative PDF stream budget exceeded")
                    }
                    rawStreamBytes
                }

                cumulativeDecompressedBytes += decompressedBytes.size.toLong()
                val streamContent = String(decompressedBytes, StandardCharsets.ISO_8859_1)
                decompressedStreams.add(streamContent)
            }

            searchIndex = streamEndKeyword + 9
        }

        // 1. Build CMap mappings from any ToUnicode streams
        val cMap = PdfCMapDecoder()
        for (content in decompressedStreams) {
            if (content.contains("beginbfchar") || content.contains("beginbfrange")) {
                cMap.parseCMap(content)
            }
        }

        // 2. Extract text from content streams using CMap and multi-column ordering
        val result = StringBuilder()
        for (content in decompressedStreams) {
            if (!content.contains("beginbfchar") && !content.contains("beginbfrange")) {
                val streamText = extractTextFromPdfStream(content, cMap)
                if (streamText.isNotBlank()) {
                    if (result.isNotEmpty()) result.append("\n")
                    result.append(streamText)
                    if (result.length >= MAX_CHARS) break
                }
            }
        }

        // If no streams contained text (e.g. uncompressed single-object PDF), scan top-level BT..ET
        if (result.isBlank()) {
            val directText = extractTextFromPdfStream(text, cMap)
            if (directText.isNotBlank()) {
                result.append(directText)
            }
        }

        return result.toString()
    }

    private fun decompressFlate(compressed: ByteArray, maxBytes: Long = MAX_STREAM_BYTES): ByteArray? {
        return try {
            InflaterInputStream(ByteArrayInputStream(compressed)).use { inflater ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var len: Int
                var total = 0L
                while (inflater.read(buf).also { len = it } != -1) {
                    total += len
                    if (total > maxBytes) return null
                    out.write(buf, 0, len)
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Extracts text from PDF text operators between BT (Begin Text) and ET (End Text):
     * - (Text) Tj
     * - [(T) -120 (ext)] TJ
     * - ' (Text)
     * - " (Text)
     * - <Hex> Tj
     *
     * Orders text spatially to preserve natural reading order in multi-column layouts.
     */
    internal fun extractTextFromPdfStream(content: String, cMap: PdfCMapDecoder? = null): String {
        val fragments = mutableListOf<PdfTextFragment>()
        var pos = 0

        while (pos < content.length) {
            val bt = content.indexOf("BT", pos)
            if (bt == -1) break

            val et = content.indexOf("ET", bt)
            val chunk = if (et != -1) {
                pos = et + 2
                content.substring(bt + 2, et)
            } else {
                pos = content.length
                content.substring(bt + 2)
            }

            parseTextOperatorsWithPosition(chunk, fragments, cMap)
        }

        if (fragments.isEmpty()) return ""

        return PdfColumnLayoutSorter.orderFragments(fragments)
    }

    private fun parseTextOperatorsWithPosition(
        chunk: String,
        fragments: MutableList<PdfTextFragment>,
        cMap: PdfCMapDecoder?
    ) {
        var currentX = 0f
        var currentY = 0f
        var startLineX = 0f

        var i = 0
        while (i < chunk.length) {
            val ch = chunk[i]

            if (ch == '(') {
                // Literal string: (...) Tj or (...) ' or (...) "
                val start = i + 1
                var depth = 1
                var j = start
                var escaped = false
                while (j < chunk.length && depth > 0) {
                    val c = chunk[j]
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '(') {
                        depth++
                    } else if (c == ')') {
                        depth--
                    }
                    j++
                }
                val rawStr = chunk.substring(start, if (depth == 0) j - 1 else j)
                val unescaped = PdfCMapDecoder.unescapePdfString(rawStr)
                if (unescaped.isNotBlank()) {
                    fragments.add(PdfTextFragment(currentX, currentY, unescaped))
                }
                i = j
            } else if (ch == '[') {
                // Array string: [...] TJ
                val start = i + 1
                val end = chunk.indexOf(']', start)
                if (end != -1) {
                    val arrayContent = chunk.substring(start, end)
                    val arrayText = extractFromArray(arrayContent, cMap)
                    if (arrayText.isNotBlank()) {
                        fragments.add(PdfTextFragment(currentX, currentY, arrayText))
                    }
                    i = end + 1
                } else {
                    i++
                }
            } else if (ch == '<' && i + 1 < chunk.length && chunk[i + 1] != '<') {
                // Hex string: <...> Tj
                val start = i + 1
                val end = chunk.indexOf('>', start)
                if (end != -1) {
                    val hex = chunk.substring(start, end).replace("\\s".toRegex(), "")
                    val decoded = cMap?.decodeHex(hex) ?: PdfCMapDecoder.decodeRawHex(hex)
                    if (decoded.isNotBlank()) {
                        fragments.add(PdfTextFragment(currentX, currentY, decoded))
                    }
                    i = end + 1
                } else {
                    i++
                }
            } else if (ch == 'T' && i + 1 < chunk.length) {
                val next = chunk[i + 1]
                if (next == 'm') {
                    // a b c d e f Tm (Set text matrix)
                    val prefix = chunk.substring(0, i).trimEnd()
                    val tokens = prefix.split(Regex("""\s+""")).takeLast(6)
                    if (tokens.size >= 6) {
                        val e = tokens[4].toFloatOrNull()
                        val f = tokens[5].toFloatOrNull()
                        if (e != null && f != null) {
                            currentX = e
                            currentY = f
                            startLineX = e
                        }
                    }
                    i += 2
                } else if (next == 'd' || next == 'D') {
                    // tx ty Td or tx ty TD (Move text position)
                    val prefix = chunk.substring(0, i).trimEnd()
                    val tokens = prefix.split(Regex("""\s+""")).takeLast(2)
                    if (tokens.size >= 2) {
                        val tx = tokens[0].toFloatOrNull() ?: 0f
                        val ty = tokens[1].toFloatOrNull() ?: 0f
                        currentX += tx
                        currentY += ty
                        startLineX = currentX
                    }
                    i += 2
                } else if (next == '*') {
                    // T* (Move to next line)
                    currentY -= 12f
                    currentX = startLineX
                    i += 2
                } else {
                    i++
                }
            } else {
                i++
            }
        }
    }

    /**
     * Extracts text and kerning adjustments from a TJ array:
     * - Strings in (...) or <...>
     * - Negative kerning numbers <= -100 represent word spaces.
     */
    private fun extractFromArray(arrayStr: String, cMap: PdfCMapDecoder?): String {
        val result = StringBuilder()
        var i = 0
        while (i < arrayStr.length) {
            val ch = arrayStr[i]
            if (ch == '(') {
                val start = i + 1
                var depth = 1
                var j = start
                var escaped = false
                while (j < arrayStr.length && depth > 0) {
                    val c = arrayStr[j]
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '(') {
                        depth++
                    } else if (c == ')') {
                        depth--
                    }
                    j++
                }
                val raw = arrayStr.substring(start, if (depth == 0) j - 1 else j)
                result.append(PdfCMapDecoder.unescapePdfString(raw))
                i = j
            } else if (ch == '<' && i + 1 < arrayStr.length && arrayStr[i + 1] != '<') {
                val start = i + 1
                val end = arrayStr.indexOf('>', start)
                if (end != -1) {
                    val hex = arrayStr.substring(start, end).replace("\\s".toRegex(), "")
                    val decoded = cMap?.decodeHex(hex) ?: PdfCMapDecoder.decodeRawHex(hex)
                    result.append(decoded)
                    i = end + 1
                } else {
                    i++
                }
            } else if (ch == '-' || ch in '0'..'9') {
                // Kerning value: check if negative kerning indicates word space
                val numStart = i
                while (i < arrayStr.length && (arrayStr[i] == '-' || arrayStr[i] == '.' || arrayStr[i] in '0'..'9')) {
                    i++
                }
                val numStr = arrayStr.substring(numStart, i)
                val kerning = numStr.toFloatOrNull()
                if (kerning != null && kerning <= -100f) {
                    if (result.isNotEmpty() && !result.endsWith(" ")) {
                        result.append(" ")
                    }
                }
            } else {
                i++
            }
        }
        return result.toString()
    }

    internal fun decodeHex(hex: String): String = PdfCMapDecoder.decodeRawHex(hex)

    private class BoundedInputStream(
        inputStream: InputStream,
        private val maxBytes: Long
    ) : java.io.FilterInputStream(inputStream) {
        private var bytesRead = 0L

        override fun read(): Int {
            if (bytesRead >= maxBytes) {
                throw SecurityException("Exceeded maximum PDF stream limit: $maxBytes bytes")
            }
            val b = super.read()
            if (b != -1) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (bytesRead >= maxBytes) {
                throw SecurityException("Exceeded maximum PDF stream limit: $maxBytes bytes")
            }
            val toRead = minOf(len.toLong(), maxBytes - bytesRead).toInt()
            val count = super.read(b, off, toRead)
            if (count > 0) bytesRead += count
            return count
        }
    }
}
