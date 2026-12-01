package com.agentdesk.core.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.agentdesk.core.persistence.di.PersistenceModule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device instrumentation verification for SQLCipher native library loading
 * and encrypted Room database initialization.
 */
@RunWith(AndroidJUnit4::class)
class SqlCipherInstrumentationTest {

    @Test
    fun nativeSqlCipherLoadsOnAndroidDevice() {
        val loaded = PersistenceModule.resolveSqlCipherAvailability()
        assertTrue("Expected libsqlcipher.so to load on Android device", loaded)
    }

    @Test
    fun databaseInitializesWithEncryptedStorageAndIsNotPlaintext() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val passphraseProvider = PersistenceModule.provideDatabasePassphraseProvider(context)
        val db = PersistenceModule.provideDatabase(context, passphraseProvider)
        try {
            val dbFile = context.getDatabasePath("agentdesk.db")
            // Trigger database open via a lightweight query
            db.openHelper.readableDatabase
            assertTrue("Expected agentdesk.db to exist after opening", dbFile.exists())
            assertFalse(
                "agentdesk.db must be SQLCipher-encrypted, not plaintext SQLite",
                com.agentdesk.core.persistence.db.DatabaseMigrationHelper.isPlaintext(dbFile)
            )
        } finally {
            db.close()
        }
    }
}
