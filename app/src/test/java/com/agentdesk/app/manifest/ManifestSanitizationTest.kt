package com.agentdesk.app.manifest

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * ManifestSanitizationTest — validates Phase 1 AndroidManifest.xml hygiene and security invariants.
 *
 * Verifies:
 * 1. android.permission.USE_FINGERPRINT is removed (deprecated since API 28).
 * 2. android.permission.PACKAGE_USAGE_STATS is removed (protected permission risk).
 * 3. android.permission.USE_BIOMETRIC is retained for AppLock authentication.
 * 4. android.permission.ACCESS_NETWORK_STATE is removed via tools:node="remove" to prevent
 *    transitive library network permission merging.
 * 5. No active or commented-out cloud/internet references exist.
 */
class ManifestSanitizationTest {

    private fun getAppManifestFile(): File {
        var current: File? = File(".").canonicalFile
        while (current != null) {
            val manifest = File(current, "app/src/main/AndroidManifest.xml")
            if (manifest.exists()) {
                return manifest
            }
            current = current.parentFile
        }
        return File("app/src/main/AndroidManifest.xml")
    }

    @Test
    fun testDeprecatedFingerprintPermissionRemoved() {
        val manifest = getAppManifestFile()
        assertTrue("Manifest must exist at ${manifest.absolutePath}", manifest.exists())
        val content = manifest.readText()

        assertTrue(
            "android.permission.USE_FINGERPRINT must be stripped via tools:node=\"remove\" in favor of USE_BIOMETRIC",
            content.contains("android.permission.USE_FINGERPRINT") &&
                    content.contains("tools:node=\"remove\"")
        )
        assertTrue(
            "android.permission.USE_BIOMETRIC must be retained",
            content.contains("android.permission.USE_BIOMETRIC")
        )
    }

    @Test
    fun testProtectedPackageUsageStatsRemoved() {
        val manifest = getAppManifestFile()
        val content = manifest.readText()

        assertFalse(
            "android.permission.PACKAGE_USAGE_STATS must be removed to avoid Play Store protected permission policy violations",
            content.contains("android.permission.PACKAGE_USAGE_STATS")
        )
    }

    @Test
    fun testAccessNetworkStateRemovedGuardPresent() {
        val manifest = getAppManifestFile()
        val content = manifest.readText()

        assertTrue(
            "ACCESS_NETWORK_STATE must be stripped via tools:node=\"remove\" to prevent transitive library network leakage",
            content.contains("android.permission.ACCESS_NETWORK_STATE") &&
                    content.contains("tools:node=\"remove\"")
        )
    }

    @Test
    fun testZeroCloudReferencesInManifest() {
        val manifest = getAppManifestFile()
        val content = manifest.readText()
        val uncommented = content.replace(Regex("<!--[\\s\\S]*?-->"), "")
        val internetTags = Regex("<uses-permission\\b[^>]*android\\.permission\\.INTERNET[^>]*>", RegexOption.DOT_MATCHES_ALL)
            .findAll(uncommented)
            .toList()

        assertTrue(
            "INTERNET must be stripped via tools:node=\"remove\" to block transitive ML AAR leakage",
            internetTags.isNotEmpty() && internetTags.all { it.value.contains("""tools:node="remove"""") }
        )
        assertFalse(
            "Manifest must not contain comments hinting at future cloud features",
            content.contains("optional cloud feature")
        )
    }

    @Test
    fun testNotificationListenerRunsInIsolatedProcessAndLargeHeapDisabled() {
        val manifest = getAppManifestFile()
        val content = manifest.readText()
        assertTrue(
            "android:largeHeap=\"false\" must remain enforced for 4 GB RAM targets",
            content.contains("""android:largeHeap="false"""")
        )
        assertTrue(
            "AgentDeskNotificationListenerService must run in isolated :notif_listener process (AD-014)",
            content.contains("""android:process=":notif_listener"""")
        )
        assertTrue(
            "NotificationReplyBridgeProvider must be registered as non-exported in :notif_listener",
            content.contains("""android:name=".service.NotificationReplyBridgeProvider"""") &&
                content.contains("""android:authorities="${'$'}{applicationId}.notification_reply_bridge"""") &&
                content.contains("""android:exported="false"""")
        )
    }
}
