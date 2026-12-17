package com.agentdesk.app.share

import com.agentdesk.knowledge.handler.IngestSecurityValidator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Tests URI and stream security hardening in ShareReceiver & LibraryImport paths.
 * Enforces rejection of file:// URIs, confused deputy path traversal,
 * private directories (databases/, shared_prefs/), and validates magic bytes.
 */
class ShareReceiverSecurityTest {

    @Test
    fun testRejectFileUriSchemes() {
        assertFalse(
            "file:// URIs must be strictly rejected",
            IngestSecurityValidator.isUriStringSafe(uriString = "file:///data/local/tmp/exploit.txt")
        )
        assertFalse(
            "file:// pointing to system files must be rejected",
            IngestSecurityValidator.isUriStringSafe(uriString = "file:///etc/passwd")
        )
    }

    @Test
    fun testRejectPathTraversal() {
        assertFalse(
            "Path traversal with .. must be rejected",
            IngestSecurityValidator.isUriStringSafe(
                uriString = "content://com.agentdesk.provider/../../databases/agentdesk.db"
            )
        )
        assertFalse(
            "URL encoded path traversal %2e%2e must be rejected",
            IngestSecurityValidator.isUriStringSafe(
                uriString = "content://com.agentdesk.provider/%2e%2e/%2e%2e/databases/agentdesk.db"
            )
        )
    }

    @Test
    fun testRejectPrivateStorageTargets() {
        assertFalse(
            "Targeting databases directory must be rejected",
            IngestSecurityValidator.isUriStringSafe(
                uriString = "content://com.agentdesk.provider/data/data/com.agentdesk/databases/agentdesk.db"
            )
        )
        assertFalse(
            "Targeting shared_prefs directory must be rejected",
            IngestSecurityValidator.isUriStringSafe(
                uriString = "content://com.agentdesk.provider/shared_prefs/secret.xml"
            )
        )
        assertFalse(
            "Targeting app_webview directory must be rejected",
            IngestSecurityValidator.isUriStringSafe(
                uriString = "content://com.agentdesk.provider/app_webview/cookies"
            )
        )
    }

    @Test
    fun testAllowLegitimateContentUri() {
        assertTrue(
            "Legitimate content URI from external storage must be accepted",
            IngestSecurityValidator.isUriStringSafe(
                uriString = "content://media/external/file/12345"
            )
        )
    }

    @Test
    fun testMagicByteValidationDocxPdfUtf8() {
        // DOCX magic bytes: valid OOXML ZIP container
        val docx = File.createTempFile("test", ".docx").apply {
            java.util.zip.ZipOutputStream(outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("[Content_Types].xml"))
                zip.write("<Types/>".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.putNextEntry(java.util.zip.ZipEntry("word/document.xml"))
                zip.write("<w:document/>".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            deleteOnExit()
        }
        assertTrue("Valid DOCX magic header must pass", IngestSecurityValidator.verifyMagicBytes(docx))

        // PDF magic bytes: %PDF-
        val pdf = File.createTempFile("test", ".pdf").apply {
            writeText("%PDF-1.4\n1 0 obj\n<<>>\nendobj", Charsets.US_ASCII)
            deleteOnExit()
        }
        assertTrue("Valid PDF magic header must pass", IngestSecurityValidator.verifyMagicBytes(pdf))

        // UTF-8 markdown
        val md = File.createTempFile("test", ".md").apply {
            writeText("# Architecture\nSafe UTF-8 content.", Charsets.UTF_8)
            deleteOnExit()
        }
        assertTrue("Valid UTF-8 text must pass", IngestSecurityValidator.verifyMagicBytes(md))

        // Insecure binary executable / corrupted stream
        val binary = File.createTempFile("exploit", ".bin").apply {
            writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x00, 0x00, 0x00, 0x00))
            deleteOnExit()
        }
        assertFalse("Raw binary / ELF header must be rejected", IngestSecurityValidator.verifyMagicBytes(binary))
    }
}
