package com.agentdesk.knowledge.handler

import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.net.Uri
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class IngestSecurityValidatorTest {

    private class MockAppContext(private val privateDataPath: String) : ContextWrapper(null) {
        override fun getApplicationInfo(): ApplicationInfo {
            return ApplicationInfo().apply {
                dataDir = privateDataPath
            }
        }
    }

    @Test
    fun isUriSafe_handlesNullGracefully() {
        assertFalse(IngestSecurityValidator.isUriSafe(null))
        assertFalse(IngestSecurityValidator.isUriSafe(MockAppContext("/data/data/com.agentdesk"), null))
        assertFalse(IngestSecurityValidator.isUriStringSafe(uriString = null))
        assertFalse(IngestSecurityValidator.isUriStringSafe(uriString = ""))
        assertFalse(IngestSecurityValidator.isUriStringSafe(uriString = "   "))
    }

    @Test
    fun isUriSafe_rejectsFileUriSchemes() {
        val dangerousFileUris = listOf(
            "file:///etc/passwd",
            "file:///storage/emulated/0/DCIM/private.png",
            "file:///data/user/0/com.agentdesk/databases/agentdesk.db",
            "file://localhost/etc/shadow",
            "file:///sdcard/Download/payload.apk"
        )

        for (uriStr in dangerousFileUris) {
            assertFalse("Expected file URI to be rejected: $uriStr", IngestSecurityValidator.isUriStringSafe(uriString = uriStr))
        }
    }

    @Test
    fun isUriSafe_rejectsPathTraversal() {
        val traversalUris = listOf(
            "content://com.agentdesk.provider/../../etc/passwd",
            "content://media/external/../../../data/user/0/com.agentdesk/databases/agentdesk.db",
            "content://com.agentdesk.provider/docs/../secrets.txt",
            "content://com.agentdesk.provider/folder/..",
            "content://com.agentdesk.provider/documents/..\\..\\windows\\system32"
        )

        for (uriStr in traversalUris) {
            assertFalse("Expected path traversal to be rejected: $uriStr", IngestSecurityValidator.isUriStringSafe(uriString = uriStr))
        }
    }

    @Test
    fun isUriSafe_rejectsInternalAppDatabasesAndSharedPrefs() {
        val privatePaths = listOf(
            "content://com.agentdesk/databases/agentdesk.db",
            "content://com.agentdesk/databases/agentdesk_encrypted.db",
            "content://com.agentdesk/shared_prefs/com.agentdesk_preferences.xml",
            "content://com.agentdesk/shared_prefs/vault_keys.xml",
            "content://com.agentdesk/app_webview/Cookies",
            "content://com.agentdesk/no_backup/secret_keys",
            "content://com.agentdesk/databases",
            "content://com.agentdesk/shared_prefs"
        )

        for (uriStr in privatePaths) {
            assertFalse("Expected private app directory path to be rejected: $uriStr", IngestSecurityValidator.isUriStringSafe(uriString = uriStr))
        }
    }

    @Test
    fun isUriSafe_withContext_rejectsAppPrivateDataDir() {
        val context = MockAppContext("/data/user/0/com.agentdesk")
        val privateDataUris = listOf(
            "content://com.agentdesk/data/user/0/com.agentdesk/files/secret_note.txt",
            "content://com.agentdesk/data/user/0/com.agentdesk/databases/agentdesk.db",
            "content://com.agentdesk/data/user/0/com.agentdesk/cache/private_cache"
        )

        for (uriStr in privateDataUris) {
            assertFalse("Expected dataDir path to be rejected with context: $uriStr", IngestSecurityValidator.isUriStringSafe(context, uriStr))
        }
    }

    @Test
    fun isUriSafe_rejectsNullBytePaths() {
        val nullByteUris = listOf(
            "content://media/external/document.pdf\u0000.txt",
            "content://com.agentdesk/files/valid.docx\u0000/../../etc/passwd",
            "content://media/external/file%00.txt",
            "content://com.agentdesk/query?param=test\u0000"
        )

        for (uriStr in nullByteUris) {
            assertFalse("Expected null byte in URI to be rejected: $uriStr", IngestSecurityValidator.isUriStringSafe(uriString = uriStr))
        }
    }

    @Test
    fun isUriSafe_acceptsValidContentUris() {
        val validUris = listOf(
            "content://media/external/documents/12345",
            "content://com.android.providers.media.documents/document/document%3A999",
            "content://com.google.android.apps.docs.storage/document/acc%3D1%3Bdoc%3D100"
        )

        for (uriStr in validUris) {
            assertTrue("Expected valid content URI to be accepted: $uriStr", IngestSecurityValidator.isUriStringSafe(uriString = uriStr))
        }
    }

    @Test
    fun verifyMagicBytes_acceptsValidDocx() {
        val docxFile = File.createTempFile("test_valid", ".docx").apply {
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
        assertTrue("Valid DOCX magic header must be accepted", IngestSecurityValidator.verifyMagicBytes(docxFile))
    }

    @Test
    fun verifyMagicBytes_acceptsValidPdf() {
        val pdfFile = File.createTempFile("test_valid", ".pdf").apply {
            writeBytes("%PDF-1.7\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF".toByteArray(Charsets.US_ASCII))
            deleteOnExit()
        }
        assertTrue("Valid PDF magic header must be accepted", IngestSecurityValidator.verifyMagicBytes(pdfFile))
    }

    @Test
    fun verifyMagicBytes_acceptsCleanUtf8TextAndMarkdown() {
        val markdownFile = File.createTempFile("test_doc", ".md").apply {
            val content = """
                # Executive Project Overview
                ## Architectural Principles
                - Zero cloud egress
                - On-device local Room storage
                - Quantized int8 SIMD embeddings

                Multilingual validation:
                日本語のテスト、한국어 문서、Français: Élève et été.
                Emoji: 🚀🎉🔒
            """.trimIndent()
            writeBytes(content.toByteArray(Charsets.UTF_8))
            deleteOnExit()
        }
        assertTrue("Clean UTF-8 markdown file must be accepted", IngestSecurityValidator.verifyMagicBytes(markdownFile))

        val plainTextFile = File.createTempFile("test_plain", ".txt").apply {
            writeBytes("Simple plain text document content for indexing.".toByteArray(Charsets.UTF_8))
            deleteOnExit()
        }
        assertTrue("Clean plain text file must be accepted", IngestSecurityValidator.verifyMagicBytes(plainTextFile))
    }

    @Test
    fun verifyMagicBytes_rejectsBinaryExecutableBlobs() {
        // Standard ELF header: \x7fELF followed by 64-bit ELF ident
        val elfFile = File.createTempFile("test_exec", ".bin").apply {
            writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00))
            deleteOnExit()
        }
        assertFalse("ELF binary executable header must be rejected", IngestSecurityValidator.verifyMagicBytes(elfFile))

        // Minimal 4-byte \x7fELF
        val minimalElf = File.createTempFile("minimal_elf", ".so").apply {
            writeBytes(byteArrayOf(0x7F, 0x45, 0x4C, 0x46))
            deleteOnExit()
        }
        assertFalse("Minimal \\x7fELF header must be rejected", IngestSecurityValidator.verifyMagicBytes(minimalElf))

        // Raw binary payload with multiple NUL bytes
        val binaryFile = File.createTempFile("bad_binary", ".bin").apply {
            writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x12, 0x34, 0x56, 0x78))
            deleteOnExit()
        }
        assertFalse("Binary payload with null bytes must be rejected", IngestSecurityValidator.verifyMagicBytes(binaryFile))
    }

    @Test
    fun verifyMagicBytes_and_isFileSizeSafe_rejectsFilesExceeding25MbCap() {
        val oversizedFile = File.createTempFile("oversized_test", ".tmp").apply {
            deleteOnExit()
        }

        // Set length to 25 MB + 1 byte
        val oversizedBytes = IngestSecurityValidator.MAX_INGEST_BYTES + 1L
        RandomAccessFile(oversizedFile, "rw").use { raf ->
            raf.setLength(oversizedBytes)
            // Write DOCX magic bytes at the start so magic byte check alone would pass
            raf.seek(0)
            raf.write(IngestSecurityValidator.DOCX_MAGIC)
        }

        assertFalse("Oversized file (> 25MB) must be rejected by isFileSizeSafe", IngestSecurityValidator.isFileSizeSafe(oversizedFile))
        assertFalse("Oversized byte count must be rejected", IngestSecurityValidator.isFileSizeSafe(oversizedBytes))
        assertFalse("Oversized file must be rejected by verifyMagicBytes", IngestSecurityValidator.verifyMagicBytes(oversizedFile))

        // Exactly 25 MB file should be within the size cap
        assertTrue("Exact 25 MB byte count should be safe", IngestSecurityValidator.isFileSizeSafe(IngestSecurityValidator.MAX_INGEST_BYTES))

        // A small valid file must be accepted
        val smallFile = File.createTempFile("small_test", ".txt").apply {
            writeBytes("Safe small file".toByteArray(Charsets.UTF_8))
            deleteOnExit()
        }
        assertTrue("Small file must be accepted by isFileSizeSafe", IngestSecurityValidator.isFileSizeSafe(smallFile))
    }

    @Test
    fun verifyMagicBytes_rejectsEmptyOrNonExistentFiles() {
        val emptyFile = File.createTempFile("empty_test", ".txt").apply {
            deleteOnExit()
        }
        assertFalse("Empty file (0 bytes) must be rejected", IngestSecurityValidator.verifyMagicBytes(emptyFile))

        val nonExistentFile = File("non_existent_file_path_12345.docx")
        assertFalse("Non-existent file must be rejected", IngestSecurityValidator.verifyMagicBytes(nonExistentFile))
    }
}
