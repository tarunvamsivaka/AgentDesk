package com.agentdesk.knowledge.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.DeflaterOutputStream

class PdfTextExtractorTest {

    @Test
    fun testExtractTextFromValidUncompressedPdf() {
        val pdfContent = buildString {
            append("%PDF-1.4\n")
            append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
            append("3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 4 0 R >>\nendobj\n")
            append("4 0 obj\n<< /Length 50 >>\nstream\n")
            append("BT\n/F1 12 Tf\n(AgentDesk On-Device PDF) Tj\nET\n")
            append("endstream\nendobj\n")
            append("trailer\n<< /Root 1 0 R >>\n%%EOF")
        }

        val extracted = PdfTextExtractor.extractText(
            ByteArrayInputStream(pdfContent.toByteArray(StandardCharsets.ISO_8859_1))
        )
        assertNotNull(extracted)
        assertTrue(
            "Extracted text should contain 'AgentDesk On-Device PDF', got: $extracted",
            extracted!!.contains("AgentDesk On-Device PDF")
        )
    }

    @Test
    fun testExtractTextWithArrayTjAndHexOperators() {
        val streamContent = "BT /F1 12 Tf [(Hello) 20 (World)] TJ <4167656E74> Tj ET"
        val extracted = PdfTextExtractor.extractTextFromPdfStream(streamContent)
        assertTrue(extracted.contains("HelloWorld"))
        assertTrue(extracted.contains("Agent"))
    }

    @Test
    fun testTJArrayOperatorWithKerningWordBoundaries() {
        // Negative kerning <= -100 indicates a word space in PDF TJ arrays
        val streamContent = "BT /F1 12 Tf [(On-Device) -150 (Privacy) -120 (First) 20 (Engine)] TJ ET"
        val extracted = PdfTextExtractor.extractTextFromPdfStream(streamContent)
        assertTrue(
            "Expected 'On-Device Privacy FirstEngine', got '$extracted'",
            extracted.contains("On-Device Privacy FirstEngine")
        )
    }

    @Test
    fun testExtractTextFromFlateCompressedPdf() {
        val rawStream = "BT /F1 14 Tf (Confidential Local Document) Tj ET".toByteArray(StandardCharsets.ISO_8859_1)
        val deflated = deflate(rawStream)

        val header = "%PDF-1.5\n1 0 obj\n<< /Type /Page >>\nendobj\n2 0 obj\n<< /Filter /FlateDecode /Length ${deflated.size} >>\nstream\n"
        val footer = "\nendstream\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF"

        val baos = ByteArrayOutputStream()
        baos.write(header.toByteArray(StandardCharsets.ISO_8859_1))
        baos.write(deflated)
        baos.write(footer.toByteArray(StandardCharsets.ISO_8859_1))

        val extracted = PdfTextExtractor.extractText(ByteArrayInputStream(baos.toByteArray()))
        assertNotNull(extracted)
        assertTrue(
            "Extracted text should decompress Flate stream, got: $extracted",
            extracted!!.contains("Confidential Local Document")
        )
    }

    @Test
    fun testRejectNonPdfFile() {
        val nonPdf = "This is definitely not a PDF document.".toByteArray(Charsets.UTF_8)
        val extracted = PdfTextExtractor.extractText(ByteArrayInputStream(nonPdf))
        assertNull("Non-PDF stream must be rejected", extracted)
    }

    @Test
    fun testRejectEncryptedPasswordProtectedPdf() {
        val encryptedPdf = buildString {
            append("%PDF-1.6\n")
            append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
            append("3 0 obj\n<< /Type /Page >>\nendobj\n")
            append("4 0 obj\n<< /Filter /Standard /V 4 /R 4 /Length 128 >>\nendobj\n")
            append("trailer\n<< /Root 1 0 R /Encrypt 4 0 R >>\n%%EOF")
        }

        val extracted = PdfTextExtractor.extractText(
            ByteArrayInputStream(encryptedPdf.toByteArray(StandardCharsets.ISO_8859_1))
        )
        assertNull("Encrypted PDF must be gracefully rejected returning null", extracted)
    }

    @Test
    fun testRejectOversizedStream() {
        val fakeOversizedStream = object : InputStream() {
            private var count = 0L
            private val magic = "%PDF-".toByteArray()
            override fun read(): Int {
                count++
                if (count <= 5) return magic[(count - 1).toInt()].toInt()
                return if (count > PdfTextExtractor.MAX_STREAM_BYTES + 10) -1 else 0x20
            }
        }
        val extracted = PdfTextExtractor.extractText(fakeOversizedStream)
        assertNull("Streams exceeding 25 MB must be rejected", extracted)
    }

    @Test
    fun testRejectExceedingPageCap() {
        // Construct PDF with > 500 pages
        val sb = StringBuilder()
        sb.append("%PDF-1.4\n")
        for (i in 1..505) {
            sb.append("$i 0 obj\n<< /Type /Page >>\nendobj\n")
        }
        sb.append("trailer << >>\n%%EOF")

        val extracted = PdfTextExtractor.extractText(ByteArrayInputStream(sb.toString().toByteArray()))
        assertNull("PDF exceeding 500-page cap must be rejected", extracted)
    }

    @Test
    fun testExtractTextWithToUnicodeCMap() {
        val cmapStream = """
            /CIDInit /ProcSet findresource begin
            12 dict begin
            begincmap
            /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
            /CMapName /Custom-ToUnicode def
            1 begincodespacerange
            <0001> <FFFF>
            endcodespacerange
            2 beginbfchar
            <0001> <0041>
            <0002> <0042>
            endbfchar
            1 beginbfrange
            <0003> <0005> <0043>
            endbfrange
            endcmap
            CMapName currentdict /CMap defineresource pop
            end
            end
        """.trimIndent()

        val textStream = "BT /F1 12 Tf <00010002000300040005> Tj ET"

        val pdf = buildString {
            append("%PDF-1.4\n")
            append("1 0 obj\n<< /Type /Page /Contents 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Length ${textStream.length} >>\nstream\n")
            append(textStream)
            append("\nendstream\nendobj\n")
            append("3 0 obj\n<< /Type /CMap /Length ${cmapStream.length} >>\nstream\n")
            append(cmapStream)
            append("\nendstream\nendobj\n")
            append("trailer\n<< /Root 1 0 R >>\n%%EOF")
        }

        val extracted = PdfTextExtractor.extractText(
            ByteArrayInputStream(pdf.toByteArray(StandardCharsets.ISO_8859_1))
        )
        assertNotNull(extracted)
        // 0001 -> A, 0002 -> B, 0003 -> C, 0004 -> D, 0005 -> E
        assertTrue("Expected 'ABCDE' from CMap decoding, got '$extracted'", extracted!!.contains("ABCDE"))
    }

    @Test
    fun testMultiColumnTextOrdering() {
        // Multi-column layout:
        // Left column: X=50, Y=700 ("Col 1 Top"), Y=650 ("Col 1 Bottom")
        // Right column: X=350, Y=700 ("Col 2 Top"), Y=650 ("Col 2 Bottom")
        // In natural stream, right column top was written before left column bottom:
        val content = buildString {
            append("BT 1 0 0 1 50 700 Tm (Col 1 Top) Tj ET\n")
            append("BT 1 0 0 1 350 700 Tm (Col 2 Top) Tj ET\n")
            append("BT 1 0 0 1 50 650 Tm (Col 1 Bottom) Tj ET\n")
            append("BT 1 0 0 1 350 650 Tm (Col 2 Bottom) Tj ET\n")
        }

        val extracted = PdfTextExtractor.extractTextFromPdfStream(content)
        assertNotNull(extracted)

        val idxC1Top = extracted.indexOf("Col 1 Top")
        val idxC1Bottom = extracted.indexOf("Col 1 Bottom")
        val idxC2Top = extracted.indexOf("Col 2 Top")
        val idxC2Bottom = extracted.indexOf("Col 2 Bottom")

        assertTrue(idxC1Top != -1 && idxC1Bottom != -1 && idxC2Top != -1 && idxC2Bottom != -1)
        // Column 1 should be completely read before Column 2
        assertTrue("Col 1 Top must precede Col 1 Bottom", idxC1Top < idxC1Bottom)
        assertTrue("Col 1 Bottom must precede Col 2 Top", idxC1Bottom < idxC2Top)
        assertTrue("Col 2 Top must precede Col 2 Bottom", idxC2Top < idxC2Bottom)
    }

    @Test
    fun testScannedPdfExtractsFallbackDescriptorAndMetadata() {
        val scannedPdf = buildString {
            append("%PDF-1.4\n")
            append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
            append("3 0 obj\n<< /Type /Page /Parent 2 0 R /Resources << /XObject << /Im1 4 0 R >> >> >>\nendobj\n")
            append("4 0 obj\n<< /Type /XObject /Subtype /Image /Width 100 /Height 100 >>\nstream\n[binary image data]\nendstream\nendobj\n")
            append("5 0 obj\n<< /Title (Scanned Property Tax Receipt) /Author (AgentDesk Scanner) >>\nendobj\n")
            append("trailer\n<< /Root 1 0 R /Info 5 0 R >>\n%%EOF")
        }

        val extracted = PdfTextExtractor.extractText(
            ByteArrayInputStream(scannedPdf.toByteArray(StandardCharsets.ISO_8859_1))
        )
        assertNotNull(extracted)
        assertTrue(extracted!!.contains("[Scanned / Image-based PDF Document - 1 page(s)]"))
        assertTrue(extracted.contains("Title: Scanned Property Tax Receipt"))
        assertTrue(extracted.contains("Author: AgentDesk Scanner"))
    }

    @Test
    fun testScannedPdfLowDensityFallback() {
        // 2-page document with 15 characters of sparse text (< 20 chars/page) and an image resource
        val sparsePdf = buildString {
            append("%PDF-1.4\n")
            append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Kids [3 0 R, 4 0 R] /Count 2 >>\nendobj\n")
            append("3 0 obj\n<< /Type /Page /Parent 2 0 R /Resources << /XObject << /Im1 5 0 R >> >> >>\nendobj\n")
            append("4 0 obj\n<< /Type /Page /Parent 2 0 R >>\nendobj\n")
            append("5 0 obj\n<< /Type /XObject /Subtype /Image /Width 50 /Height 50 >>\nstream\n[img]\nendstream\nendobj\n")
            append("6 0 obj\n<< /Length 20 >>\nstream\nBT (Sparse text) Tj ET\nendstream\nendobj\n")
            append("trailer\n<< /Root 1 0 R >>\n%%EOF")
        }

        val extracted = PdfTextExtractor.extractText(
            ByteArrayInputStream(sparsePdf.toByteArray(StandardCharsets.ISO_8859_1))
        )
        assertNotNull(extracted)
        assertTrue(
            "Expected fallback descriptor for low density PDF, got '$extracted'",
            extracted!!.contains("[Scanned / Image-based PDF Document - 2 page(s)]")
        )
    }

    @Test
    fun testScannedPdfWithoutMetadataProducesCleanPageDescriptor() {
        val imageOnlyPdf = buildString {
            append("%PDF-1.4\n")
            append("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Type /Pages /Kids [3 0 R, 4 0 R] /Count 2 >>\nendobj\n")
            append("3 0 obj\n<< /Type /Page /Parent 2 0 R >>\nendobj\n")
            append("4 0 obj\n<< /Type /Page /Parent 2 0 R >>\nendobj\n")
            append("trailer\n<< /Root 1 0 R >>\n%%EOF")
        }

        val extracted = PdfTextExtractor.extractText(
            ByteArrayInputStream(imageOnlyPdf.toByteArray(StandardCharsets.ISO_8859_1))
        )
        assertNotNull(extracted)
        assertTrue(extracted!!.contains("[Scanned / Image-based PDF Document - 2 page(s)]"))
    }

    @Test
    fun testExtractTextWithBfrangeArrayCMap() {
        val cmapStream = """
            /CIDInit /ProcSet findresource begin
            12 dict begin
            begincmap
            /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
            /CMapName /Custom-ToUnicode-Array def
            1 begincodespacerange
            <0001> <FFFF>
            endcodespacerange
            1 beginbfrange
            <0010> <0012> [ <0058> <0059> <005A> ]
            endbfrange
            endcmap
            CMapName currentdict /CMap defineresource pop
            end
            end
        """.trimIndent()

        val textStream = "BT /F1 12 Tf <001000110012> Tj ET"

        val pdf = buildString {
            append("%PDF-1.4\n")
            append("1 0 obj\n<< /Type /Page /Contents 2 0 R >>\nendobj\n")
            append("2 0 obj\n<< /Length ${textStream.length} >>\nstream\n")
            append(textStream)
            append("\nendstream\nendobj\n")
            append("3 0 obj\n<< /Type /CMap /Length ${cmapStream.length} >>\nstream\n")
            append(cmapStream)
            append("\nendstream\nendobj\n")
            append("trailer\n<< /Root 1 0 R >>\n%%EOF")
        }

        val extracted = PdfTextExtractor.extractText(
            ByteArrayInputStream(pdf.toByteArray(StandardCharsets.ISO_8859_1))
        )
        assertNotNull(extracted)
        // 0010 -> X (0058), 0011 -> Y (0059), 0012 -> Z (005A)
        assertTrue("Expected 'XYZ' from CMap array range decoding, got '$extracted'", extracted!!.contains("XYZ"))
    }

    @Test
    fun testEmptyCMapFallsBackToRawHexWithoutRecursion() {
        val emptyCMap = PdfCMapDecoder()
        assertEquals("Agent", emptyCMap.decodeHex("4167656E74"))
    }

    @Test
    fun testColumnLayoutSorterPreservesSingleColumnTopToBottomOrder() {
        val fragments = listOf(
            PdfTextFragment(x = 50f, y = 600f, text = "Second line"),
            PdfTextFragment(x = 50f, y = 700f, text = "First line")
        )
        assertEquals("First line\nSecond line", PdfColumnLayoutSorter.orderFragments(fragments))
    }

    private fun deflate(bytes: ByteArray): ByteArray {
        val baos = ByteArrayOutputStream()
        DeflaterOutputStream(baos).use { dos ->
            dos.write(bytes)
        }
        return baos.toByteArray()
    }
}
