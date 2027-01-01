package com.agentdesk.knowledge.parser

import java.nio.charset.StandardCharsets

/**
 * Font Character Map (CMap) parser and PDF string/hex decoder for `/ToUnicode` mapping tables.
 */
internal class PdfCMapDecoder {
    private val charMap = mutableMapOf<Int, String>()

    fun put(code: Int, unicode: String) {
        charMap[code] = unicode
    }

    fun parseCMap(cmapContent: String) {
        // 1. Parse beginbfchar ... endbfchar
        val bfCharRegex = Regex("""beginbfchar([\s\S]*?)endbfchar""")
        for (match in bfCharRegex.findAll(cmapContent)) {
            val block = match.groupValues[1]
            val entryRegex = Regex("""<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>""")
            for (entry in entryRegex.findAll(block)) {
                val srcCode = entry.groupValues[1].toIntOrNull(16) ?: continue
                val dstHex = entry.groupValues[2]
                charMap[srcCode] = decodeUtf16OrHex(dstHex)
            }
        }

        // 2. Parse beginbfrange ... endbfrange
        val bfRangeRegex = Regex("""beginbfrange([\s\S]*?)endbfrange""")
        for (match in bfRangeRegex.findAll(cmapContent)) {
            val block = match.groupValues[1]
            val rangeRegex = Regex("""<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>""")
            for (entry in rangeRegex.findAll(block)) {
                val startCode = entry.groupValues[1].toIntOrNull(16) ?: continue
                val endCode = entry.groupValues[2].toIntOrNull(16) ?: continue
                val destStart = entry.groupValues[3].toIntOrNull(16) ?: continue
                var dest = destStart
                for (code in startCode..endCode) {
                    charMap[code] = String(Character.toChars(dest))
                    dest++
                }
            }

            // Parse array format: <src1> <src2> [ <dst1> <dst2> ... ]
            val arrayRangeRegex = Regex("""<([0-9a-fA-F]+)>\s*<([0-9a-fA-F]+)>\s*\[([\s\S]*?)\]""")
            for (entry in arrayRangeRegex.findAll(block)) {
                val startCode = entry.groupValues[1].toIntOrNull(16) ?: continue
                val endCode = entry.groupValues[2].toIntOrNull(16) ?: continue
                val arrayContent = entry.groupValues[3]
                val hexRegex = Regex("""<([0-9a-fA-F]+)>""")
                var curCode = startCode
                for (hexMatch in hexRegex.findAll(arrayContent)) {
                    if (curCode > endCode) break
                    charMap[curCode] = decodeUtf16OrHex(hexMatch.groupValues[1])
                    curCode++
                }
            }
        }
    }

    fun decodeHex(hexStr: String): String {
        val cleanHex = hexStr.replace("\\s".toRegex(), "")
        if (charMap.isEmpty()) {
            return decodeRawHex(cleanHex)
        }
        val sb = StringBuilder()
        var i = 0
        val step = if (charMap.keys.any { it > 0xFF }) 4 else 2
        while (i + step <= cleanHex.length) {
            val code = cleanHex.substring(i, i + step).toIntOrNull(16)
            if (code != null && charMap.containsKey(code)) {
                sb.append(charMap[code])
            } else if (code != null && code in 32..126) {
                sb.append(code.toChar())
            }
            i += step
        }
        return if (sb.isNotEmpty()) sb.toString() else decodeRawHex(cleanHex)
    }

    private fun decodeUtf16OrHex(hex: String): String {
        return try {
            val bytes = ByteArray(hex.length / 2)
            for (i in bytes.indices) {
                bytes[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            if (bytes.size >= 2) {
                String(bytes, StandardCharsets.UTF_16BE)
            } else {
                String(bytes, StandardCharsets.ISO_8859_1)
            }
        } catch (_: Exception) {
            hex
        }
    }

    companion object {
        fun decodeRawHex(hex: String): String {
            return try {
                val cleanHex = hex.replace("\\s".toRegex(), "")
                val bytes = ByteArray(cleanHex.length / 2)
                for (i in bytes.indices) {
                    val index = i * 2
                    bytes[i] = cleanHex.substring(index, index + 2).toInt(16).toByte()
                }
                String(bytes, StandardCharsets.UTF_8).replace("\u0000", "")
            } catch (_: Exception) {
                ""
            }
        }

        fun unescapePdfString(s: String): String {
            val sb = StringBuilder()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (val next = s[i + 1]) {
                        'n' -> {
                            sb.append('\n')
                            i += 2
                        }
                        'r' -> {
                            sb.append('\r')
                            i += 2
                        }
                        't' -> {
                            sb.append('\t')
                            i += 2
                        }
                        'b' -> {
                            sb.append('\b')
                            i += 2
                        }
                        'f' -> {
                            sb.append('\u000C')
                            i += 2
                        }
                        '(' -> {
                            sb.append('(')
                            i += 2
                        }
                        ')' -> {
                            sb.append(')')
                            i += 2
                        }
                        '\\' -> {
                            sb.append('\\')
                            i += 2
                        }
                        in '0'..'7' -> {
                            var octalDigits = "" + next
                            var k = i + 2
                            while (k < s.length && k < i + 4 && s[k] in '0'..'7') {
                                octalDigits += s[k]
                                k++
                            }
                            try {
                                sb.append(octalDigits.toInt(8).toChar())
                            } catch (_: Exception) {
                                sb.append(next)
                            }
                            i = k
                        }
                        else -> {
                            sb.append(next)
                            i += 2
                        }
                    }
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
    }
}
