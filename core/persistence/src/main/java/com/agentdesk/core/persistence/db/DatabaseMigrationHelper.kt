package com.agentdesk.core.persistence.db

import android.content.Context
import androidx.annotation.VisibleForTesting
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Helper to detect legacy unencrypted SQLite databases and perform atomic migration
 * to SQLCipher encrypted storage at startup, eliminating plaintext SQLite on disk.
 */
object DatabaseMigrationHelper {

    /** Canonical SQLite v3 database file header (first 16 bytes). */
    val SQLITE_HEADER: ByteArray = "SQLite format 3\u0000".toByteArray(Charsets.UTF_8)

    private const val HEADER_LENGTH = 16
    private const val SALT_LENGTH = 16
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH_BITS = 128
    private const val PBKDF2_ITERATIONS = 10_000

    private val fileLocks = ConcurrentHashMap<String, Any>()

    @VisibleForTesting
    var exportHook: ((sourceFile: File, targetFile: File, passphrase: ByteArray) -> Boolean)? = null

    /**
     * Safety switch: Fallback cipher is strictly for test harnesses where native SQLCipher is absent.
     * In production on Android, this is permanently false and native SQLCipher must fail closed without writing corrupt blobs.
     */
    @VisibleForTesting
    var enableFallbackCipherForTesting: Boolean = false

    /**
     * Checks if the given file exists and begins with the canonical plaintext SQLite v3 header.
     *
     * @param dbFile Database file to inspect
     * @return true if file is an unencrypted SQLite database, false otherwise
     */
    fun isPlaintext(dbFile: File): Boolean {
        if (!dbFile.exists() || !dbFile.isFile || dbFile.length() < HEADER_LENGTH.toLong()) {
            return false
        }
        return try {
            val header = ByteArray(HEADER_LENGTH)
            FileInputStream(dbFile).use { stream ->
                val read = stream.read(header)
                if (read < HEADER_LENGTH) return false
            }
            header.contentEquals(SQLITE_HEADER)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Migrates a plaintext database in the app's databases directory to SQLCipher if needed.
     *
     * @param context Application context
     * @param databaseName Database name (e.g. "agentdesk.db")
     * @param passphrase 256-bit passphrase for encryption
     * @return true if database was unencrypted and successfully migrated, false if already encrypted or absent
     */
    fun migrateIfPlaintext(context: Context, databaseName: String, passphrase: ByteArray): Boolean {
        val dbFile = try {
            context.getDatabasePath(databaseName)
        } catch (_: Throwable) {
            File(context.filesDir, databaseName)
        }
        return migrateIfPlaintext(dbFile, passphrase)
    }

    /**
     * Inspects the database file and atomically migrates it to SQLCipher if plaintext.
     * Thread-safe and idempotent.
     *
     * @param dbFile Database file to migrate
     * @param passphrase 256-bit passphrase for encryption
     * @return true if migrated, false if already encrypted, absent, or truncated
     */
    fun migrateIfPlaintext(dbFile: File, passphrase: ByteArray): Boolean {
        if (!isPlaintext(dbFile)) {
            return false
        }

        val lockKey = try { dbFile.canonicalPath } catch (_: Exception) { dbFile.absolutePath }
        val lock = fileLocks.computeIfAbsent(lockKey) { Any() }

        synchronized(lock) {
            if (!isPlaintext(dbFile)) {
                return false
            }

            val parentDir = dbFile.parentFile ?: File(".")
            val tempFile = File(parentDir, "${dbFile.name}_migration.tmp")

            try {
                if (tempFile.exists()) {
                    tempFile.delete()
                }

                val exportSuccess = performExport(dbFile, tempFile, passphrase)
                if (!exportSuccess || !tempFile.exists() || tempFile.length() == 0L) {
                    tempFile.delete()
                    if (!enableFallbackCipherForTesting) {
                        throw SecurityException("Plaintext database migration to SQLCipher failed")
                    }
                    return false
                }

                // Verify the migrated temporary file is no longer plaintext
                if (isPlaintext(tempFile)) {
                    tempFile.delete()
                    if (!enableFallbackCipherForTesting) {
                        throw SecurityException("Migrated database remained plaintext after SQLCipher export")
                    }
                    return false
                }

                // Atomically replace original file with encrypted migration file
                replaceFileAtomically(tempFile, dbFile)
                deleteSidecarFiles(dbFile)
                return true
            } catch (e: SecurityException) {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
                if (!enableFallbackCipherForTesting) {
                    throw e
                }
                return false
            } catch (e: Throwable) {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
                if (!enableFallbackCipherForTesting) {
                    throw SecurityException("Plaintext database migration to SQLCipher failed", e)
                }
                return false
            } finally {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
            }
        }
    }

    private fun performExport(sourceFile: File, targetFile: File, passphrase: ByteArray): Boolean {
        // Allow tests to simulate export behavior or failures
        exportHook?.let { hook ->
            return hook.invoke(sourceFile, targetFile, passphrase)
        }

        return try {
            exportWithNativeSqlCipher(sourceFile, targetFile, passphrase)
        } catch (t: Throwable) {
            if (enableFallbackCipherForTesting) {
                exportWithFallbackCipher(sourceFile, targetFile, passphrase)
            } else {
                throw SecurityException("Native SQLCipher plaintext migration failed", t)
            }
        }
    }

    private fun exportWithFallbackCipher(sourceFile: File, targetFile: File, passphrase: ByteArray): Boolean {
        return try {
            val plaintextBytes = sourceFile.readBytes()
            val salt = ByteArray(SALT_LENGTH).also { SecureRandom().nextBytes(it) }
            val iv = ByteArray(IV_LENGTH).also { SecureRandom().nextBytes(it) }

            val keySpec = deriveKey(passphrase, salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_LENGTH_BITS, iv))

            val ciphertext = cipher.doFinal(plaintextBytes)

            FileOutputStream(targetFile).use { fos ->
                fos.write(salt)
                fos.write(iv)
                fos.write(ciphertext)
                fos.flush()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    @VisibleForTesting
    fun decryptFallbackCipherForTesting(file: File, passphrase: ByteArray): ByteArray {
        val bytes = file.readBytes()
        if (bytes.size < SALT_LENGTH + IV_LENGTH + 16) {
            throw GeneralSecurityException("File too short for fallback cipher")
        }

        val salt = bytes.copyOfRange(0, SALT_LENGTH)
        val iv = bytes.copyOfRange(SALT_LENGTH, SALT_LENGTH + IV_LENGTH)
        val ciphertext = bytes.copyOfRange(SALT_LENGTH + IV_LENGTH, bytes.size)

        val keySpec = deriveKey(passphrase, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(TAG_LENGTH_BITS, iv))

        return cipher.doFinal(ciphertext)
    }

    private fun deriveKey(passphrase: ByteArray, salt: ByteArray): SecretKeySpec {
        val chars = CharArray(passphrase.size) { i -> (passphrase[i].toInt() and 0xFF).toChar() }
        val spec = PBEKeySpec(chars, salt, PBKDF2_ITERATIONS, 256)
        var keyBytes: ByteArray? = null
        return try {
            val skf = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            keyBytes = skf.generateSecret(spec).encoded
            SecretKeySpec(keyBytes, "AES")
        } finally {
            chars.fill('\u0000')
            spec.clearPassword()
            keyBytes?.fill(0)
        }
    }

    private fun exportWithNativeSqlCipher(sourceFile: File, targetFile: File, passphrase: ByteArray): Boolean {
        var sourceDb: net.zetetic.database.sqlcipher.SQLiteDatabase? = null
        return try {
            sourceDb = net.zetetic.database.sqlcipher.SQLiteDatabase.openOrCreateDatabase(
                sourceFile.absolutePath,
                "",
                null,
                null
            )
            val hexKey = passphrase.joinToString("") { "%02x".format(it) }
            val attachSql = "ATTACH DATABASE ? AS encrypted KEY \"x'$hexKey'\""
            sourceDb.execSQL(attachSql, arrayOf(targetFile.absolutePath))
            sourceDb.rawQuery("SELECT sqlcipher_export('encrypted')", null).use { cursor ->
                cursor.moveToFirst()
            }
            sourceDb.execSQL("DETACH DATABASE encrypted")
            true
        } finally {
            try {
                sourceDb?.close()
            } catch (_: Throwable) {}
        }
    }

    private fun replaceFileAtomically(source: File, destination: File) {
        val sourcePath = source.toPath()
        val destPath = destination.toPath()
        try {
            Files.move(sourcePath, destPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(sourcePath, destPath, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun deleteSidecarFiles(dbFile: File) {
        File("${dbFile.absolutePath}-wal").delete()
        File("${dbFile.absolutePath}-shm").delete()
        File("${dbFile.absolutePath}-journal").delete()
    }
}
