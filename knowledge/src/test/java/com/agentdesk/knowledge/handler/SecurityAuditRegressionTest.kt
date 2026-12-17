package com.agentdesk.knowledge.handler

import com.agentdesk.knowledge.parser.PdfTextExtractor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SecurityAuditRegressionTest {

    @Test
    fun `verifyMagicBytes rejects non-DOCX ZIP container masquerading as DOCX or generic archive`() {
        val tempZip = File.createTempFile("fake_apk", ".zip")
        try {
            ZipOutputStream(tempZip.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zos.write("binary-manifest".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write("dex-payload".toByteArray())
                zos.closeEntry()
            }
            assertFalse(
                "APK/ZIP without DOCX entries must be rejected for DOCX mime",
                IngestSecurityValidator.verifyMagicBytes(
                    tempZip,
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                )
            )
            assertFalse(
                "APK/ZIP must be rejected when declared as application/pdf",
                IngestSecurityValidator.verifyMagicBytes(tempZip, "application/pdf")
            )
        } finally {
            tempZip.delete()
        }
    }

    @Test
    fun `verifyMagicBytes accepts genuine DOCX container with word document xml`() {
        val tempDocx = File.createTempFile("real_doc", ".docx")
        try {
            ZipOutputStream(tempDocx.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("[Content_Types].xml"))
                zos.write("<Types/>".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("word/document.xml"))
                zos.write("<w:document><w:body><w:p><w:r><w:t>Hello</w:t></w:r></w:p></w:body></w:document>".toByteArray())
                zos.closeEntry()
            }
            assertTrue(
                "Genuine DOCX must pass verifyMagicBytes",
                IngestSecurityValidator.verifyMagicBytes(
                    tempDocx,
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                )
            )
        } finally {
            tempDocx.delete()
        }
    }

    @Test
    fun `verifyMagicBytes rejects text file containing NUL byte`() {
        val tempTxt = File.createTempFile("nul_text", ".txt")
        try {
            tempTxt.writeBytes("Hello\u0000World".toByteArray())
            assertFalse(
                "Text file with embedded NUL byte must be rejected",
                IngestSecurityValidator.verifyMagicBytes(tempTxt, "text/plain")
            )
        } finally {
            tempTxt.delete()
        }
    }

    @Test
    fun `PdfTextExtractor enforces cumulative FlateDecode decompression budget across multiple streams`() {
        // Compress a 6 MB block of spaces (compresses to ~6 KB) and repeat 5 times = 30 MB > 25 MB cumulative cap
        val sixMbZeros = ByteArray(6 * 1024 * 1024) { ' '.code.toByte() }
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        deflater.setInput(sixMbZeros)
        deflater.finish()
        val compressedOut = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            compressedOut.write(buf, 0, n)
        }
        deflater.end()
        val compressedBlock = compressedOut.toByteArray()

        val pdfOut = ByteArrayOutputStream()
        pdfOut.write("%PDF-1.4\n".toByteArray())
        repeat(5) { idx ->
            pdfOut.write("${idx + 1} 0 obj\n<< /Filter /FlateDecode /Length ${compressedBlock.size} >>\nstream\n".toByteArray())
            pdfOut.write(compressedBlock)
            pdfOut.write("\nendstream\nendobj\n".toByteArray())
        }
        pdfOut.write("%%EOF\n".toByteArray())

        val extracted = PdfTextExtractor.extractText(ByteArrayInputStream(pdfOut.toByteArray()))
        assertNull(
            "Multi-stream PDF exceeding cumulative 25 MB decompression cap must be rejected safely",
            extracted
        )
    }
}
