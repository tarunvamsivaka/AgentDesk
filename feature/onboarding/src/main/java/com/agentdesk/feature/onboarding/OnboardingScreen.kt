package com.agentdesk.feature.onboarding

import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NotInterested
import androidx.compose.material.icons.filled.RemoveRedEye
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.agentdesk.core.common.model.DeviceTier

@Composable
fun OnboardingScreen(
    onComplete: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()

    LaunchedEffect(uiState.step) {
        if (uiState.step == OnboardingStep.DONE) onComplete()
    }

    LaunchedEffect(uiState.deepLinkAction) {
        uiState.deepLinkAction?.let { action ->
            try {
                val intent = Intent(action).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                // Graceful fallback if settings activity cannot be opened
            }
            viewModel.onDeepLinkHandled()
        }
    }

    Scaffold { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = uiState.step,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "onboarding_step"
            ) { step ->
                when (step) {
                    OnboardingStep.PRIVACY_CONSENT -> PrivacyConsentStep(
                        isLoading = uiState.isLoading,
                        onAccept = { viewModel.acceptConsent() }
                    )
                    OnboardingStep.DEVICE_SCAN -> DeviceScanStep(progress = uiState.scanProgress)
                    OnboardingStep.TIER_DISPLAY -> TierDisplayStep(
                        tier = uiState.deviceTier ?: DeviceTier.BALANCED,
                        onContinue = { viewModel.confirmTierAndProceed() }
                    )
                    OnboardingStep.USAGE_ACCESS_CONSENT -> UsageAccessStep(
                        isRequested = uiState.isUsageAccessRequested,
                        onOpenSettings = { viewModel.openUsageAccessSettings() },
                        onSkip = { viewModel.skipUsageAccess() },
                        onContinue = { viewModel.completeOnboarding() }
                    )
                    OnboardingStep.DONE -> {}
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Step 1: Privacy Consent
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun PrivacyConsentStep(isLoading: Boolean, onAccept: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Icon(
            imageVector = Icons.Default.Security,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(72.dp)
        )
        Text("AgentDesk", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text(
            text = "Your private, local-first copilot for files, notes, actions, and device health.",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PrivacyPoint(Icons.Default.Lock, "All data stays on your device")
                PrivacyPoint(Icons.Default.WifiOff, "No cloud sync by default")
                PrivacyPoint(Icons.Default.RemoveRedEye, "Every AI action is auditable")
                PrivacyPoint(Icons.Default.NotInterested, "No silent messages or calls")
            }
        }
        Button(
            onClick = onAccept,
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isLoading) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Text("Accept & Continue")
            }
        }
    }
}

@Composable
private fun PrivacyPoint(icon: ImageVector, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Step 2: Device Scan
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun DeviceScanStep(progress: Float) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        Icon(
            imageVector = Icons.Default.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(64.dp)
        )
        Text("Scanning Your Device", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "AgentDesk adapts its behaviour to your device capabilities.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        Text(
            "${(progress * 100).toInt()}%",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Step 3: Tier Display
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun TierDisplayStep(tier: DeviceTier, onContinue: () -> Unit) {
    val tierColor = when (tier) {
        DeviceTier.FULL      -> MaterialTheme.colorScheme.primary
        DeviceTier.BALANCED  -> MaterialTheme.colorScheme.secondary
        DeviceTier.LITE      -> MaterialTheme.colorScheme.tertiary
        DeviceTier.EMERGENCY -> MaterialTheme.colorScheme.error
    }
    val tierIcon = when (tier) {
        DeviceTier.FULL      -> Icons.Default.Star
        DeviceTier.BALANCED  -> Icons.Default.Settings
        DeviceTier.LITE      -> Icons.Default.BatteryAlert
        DeviceTier.EMERGENCY -> Icons.Default.Warning
    }
    val tierLabel = when (tier) {
        DeviceTier.FULL      -> "Full Mode"
        DeviceTier.BALANCED  -> "Balanced Mode"
        DeviceTier.LITE      -> "Lite Mode"
        DeviceTier.EMERGENCY -> "Emergency Mode"
    }
    val tierDesc = when (tier) {
        DeviceTier.FULL      -> "All features enabled. On-device AI, rich media, and full indexing."
        DeviceTier.BALANCED  -> "Most features enabled. AI suggestions with conservative resource usage."
        DeviceTier.LITE      -> "Core features only. Reduced indexing and no on-device LLM."
        DeviceTier.EMERGENCY -> "Very limited resources detected. Only essential actions are available."
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Icon(imageVector = tierIcon, contentDescription = null, tint = tierColor, modifier = Modifier.size(72.dp))
        Text(tierLabel, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = tierColor)
        Text(
            tierDesc,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(onClick = onContinue, modifier = Modifier.fillMaxWidth()) {
            Text("Continue")
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Step 4: Usage Access (Offline Habit Learning)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun UsageAccessStep(
    isRequested: Boolean,
    onOpenSettings: () -> Unit,
    onSkip: () -> Unit,
    onContinue: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Icon(
            imageVector = Icons.Default.Analytics,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(72.dp)
        )
        Text(
            text = "Offline Habit Learning",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "AgentDesk adapts to your daily routine by modeling app usage habits locally on your device.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Why is Usage Access needed?",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                PrivacyPoint(
                    Icons.Default.Lock,
                    "Zero Cloud Egress: Habit profiles remain strictly inside your local database and are never uploaded."
                )
                PrivacyPoint(
                    Icons.Default.Settings,
                    "Contextual Intelligence: Ambiguous commands are boosted based on your time-of-day app usage patterns."
                )
                PrivacyPoint(
                    Icons.Default.Security,
                    "Requires PACKAGE_USAGE_STATS permission via Android System Settings."
                )
            }
        }
        Button(
            onClick = onOpenSettings,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Open Usage Access Settings")
        }
        if (isRequested) {
            Button(
                onClick = onContinue,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
            ) {
                Text("Get Started")
            }
        } else {
            TextButton(
                onClick = onSkip,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Skip for Now")
            }
        }
    }
}
