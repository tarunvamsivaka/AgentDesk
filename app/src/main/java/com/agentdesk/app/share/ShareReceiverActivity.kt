package com.agentdesk.app.share

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.agentdesk.app.MainActivity
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.security.AppLockManager
import com.agentdesk.knowledge.handler.IngestSecurityValidator
import com.agentdesk.knowledge.handler.SharedItemHandler
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * ShareReceiverActivity — handles content shared from other apps.
 *
 * This is a one-shot, no-UI activity:
 * 1. Receives the ACTION_SEND intent.
 * 2. Copies incoming stream to quarantine cache file so large PDF/DOCX shares never abort mid-copy.
 * 3. AppLock Gating: If AppLock is active, hands off the sanitized pending share to [MainActivity]
 *    requiring user authentication before persistence.
 * 4. If unlocked, dispatches the shared content using a NonCancellable coroutine scope to [SharedItemHandler].
 * 5. Finishes immediately upon completion.
 *
 * Privacy: shared content is stored locally only. No network calls.
 * Policy: no silent actions. Content is surfaced in the Library screen for user review.
 */
@AndroidEntryPoint
class ShareReceiverActivity : FragmentActivity() {

    @Inject
    lateinit var sharedItemHandler: SharedItemHandler

    @Inject
    lateinit var appLockManager: AppLockManager

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    private val scope by lazy {
        val dispatcher = if (::ioDispatcher.isInitialized) ioDispatcher else Dispatchers.IO
        CoroutineScope(SupervisorJob() + dispatcher)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val action = intent?.action
        if (action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent?.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                intent?.getParcelableExtra(Intent.EXTRA_STREAM)
            }

            // Security check: Reject file:// schemes and validate canonical paths to prevent confused deputy directory traversal
            if (streamUri != null) {
                val scheme = streamUri.scheme?.lowercase() ?: streamUri.toString().substringBefore(":", "").lowercase()
                if (scheme == "file" || scheme.startsWith("file") || streamUri.toString().startsWith("file:", ignoreCase = true)) {
                    finish()
                    return
                }

                if (!IngestSecurityValidator.isUriSafe(this, streamUri)) {
                    finish()
                    return
                }

                val path = streamUri.path.orEmpty()
                val canonical = try {
                    File(path).canonicalPath
                } catch (_: Exception) {
                    path
                }
                if (canonical.contains("databases") || canonical.contains("shared_prefs") || canonical.contains("..")) {
                    finish()
                    return
                }
            }

            val safeIntent = Intent(intent)
            scope.launch {
                var quarantinedFile: File? = null
                var handedOffToMainActivity = false
                try {
                    withContext(NonCancellable) {
                        val isLocked = appLockManager.isLockEnabledAsync()
                        var quarantinePath: String? = null

                        if (streamUri != null) {
                            // Copy incoming stream into quarantined cache with hard 25 MB cap & magic-byte header validation
                            val validatedFile = IngestSecurityValidator.quarantineAndValidate(
                                context = this@ShareReceiverActivity,
                                uri = streamUri,
                                mimeType = intent.type
                            )
                            if (validatedFile == null) {
                                // Exceeded 25 MB cap, invalid magic bytes, or stream read error
                                return@withContext
                            }
                            quarantinedFile = validatedFile
                            quarantinePath = validatedFile.absolutePath
                            safeIntent.putExtra("EXTRA_QUARANTINE_PATH", quarantinePath)
                        }

                        if (isLocked) {
                            // App is locked: Store validated share in process-internal handoff store
                            // and launch MainActivity for authentication challenge without trusting external extras.
                            val deferredShare = Intent(Intent.ACTION_SEND).apply {
                                type = intent.type
                                streamUri?.let { putExtra(Intent.EXTRA_STREAM, it) }
                                quarantinePath?.let { putExtra("EXTRA_QUARANTINE_PATH", it) }
                                intent.getStringExtra(Intent.EXTRA_TEXT)?.let { putExtra(Intent.EXTRA_TEXT, it) }
                                intent.getStringExtra(Intent.EXTRA_SUBJECT)?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
                            }
                            PendingShareStore.store(deferredShare)
                            val mainIntent = Intent(this@ShareReceiverActivity, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            }
                            startActivity(mainIntent)
                            handedOffToMainActivity = true
                        } else {
                            // App is unlocked: Process directly in background
                            sharedItemHandler.handle(safeIntent)
                        }
                    }
                } catch (_: Exception) {
                    // Non-fatal: shared item ingestion is best-effort
                } finally {
                    if (!handedOffToMainActivity) {
                        withContext(NonCancellable) {
                            quarantinedFile?.let { file ->
                                if (file.exists()) {
                                    file.delete()
                                }
                            }
                        }
                    }
                    if (!isFinishing && !isDestroyed) {
                        finish()
                    }
                }
            }
        } else {
            finish()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
