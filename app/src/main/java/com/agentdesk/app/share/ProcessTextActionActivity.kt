package com.agentdesk.app.share

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import com.agentdesk.app.MainActivity
import com.agentdesk.app.ui.theme.AgentDeskTheme
import com.agentdesk.core.security.ScamAnalysisResult
import com.agentdesk.core.security.ScamTextGuard
import com.agentdesk.core.security.ScamVerdict
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Handles Android [Intent.ACTION_PROCESS_TEXT] so users can highlight text in any app
 * (WhatsApp, SMS, Browser, Gmail) and run a 100% offline Scam & Phishing check in < 5 ms
 * without switching apps or sending any data over the network (Wave 1 AD-011).
 */
@AndroidEntryPoint
class ProcessTextActionActivity : FragmentActivity() {

    @Inject
    lateinit var scamTextGuard: ScamTextGuard

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        val selectedText = intent
            ?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
            ?.toString()
            ?.trim()
            .orEmpty()

        if (selectedText.isBlank()) {
            finish()
            return
        }

        val analysis = scamTextGuard.analyze(selectedText)

        setContent {
            AgentDeskTheme {
                ProcessTextScamSheet(
                    selectedPreview = selectedText.take(220),
                    analysis = analysis,
                    onCopySummary = {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("AgentDesk Scam Check", analysis.summary)
                        )
                        Toast.makeText(this, "Summary copied offline", Toast.LENGTH_SHORT).show()
                    },
                    onOpenInAgentDesk = {
                        val chatIntent = Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                            putExtra("EXTRA_INITIAL_PROMPT", "Check this message: $selectedText")
                        }
                        startActivity(chatIntent)
                        finish()
                    },
                    onDismiss = { finish() }
                )
            }
        }
    }
}

@Composable
private fun ProcessTextScamSheet(
    selectedPreview: String,
    analysis: ScamAnalysisResult,
    onCopySummary: () -> Unit,
    onOpenInAgentDesk: () -> Unit,
    onDismiss: () -> Unit
) {
    val badgeColor = when (analysis.verdict) {
        ScamVerdict.HIGH_RISK_PHISHING -> MaterialTheme.colorScheme.error
        ScamVerdict.MEDIUM_RISK_SUSPICIOUS -> Color(0xFFD97706)
        ScamVerdict.LOW_RISK_NORMAL -> Color(0xFF15803D)
    }
    val badgeTitle = when (analysis.verdict) {
        ScamVerdict.HIGH_RISK_PHISHING -> "High Risk • Likely Scam"
        ScamVerdict.MEDIUM_RISK_SUSPICIOUS -> "Suspicious • Verify First"
        ScamVerdict.LOW_RISK_NORMAL -> "Looks Normal • Offline Check"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            ),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                ),
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(badgeColor)
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 20.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = badgeColor.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = badgeTitle,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = analysis.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "\"$selectedPreview\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onCopySummary,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Copy")
                        }
                        Button(
                            onClick = onOpenInAgentDesk,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Open App")
                        }
                    }
                }
            }
        }
    }
}
