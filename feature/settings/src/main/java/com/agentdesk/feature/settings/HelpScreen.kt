package com.agentdesk.feature.settings

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Data model representing an architectural trust pillar in AgentDesk.
 */
@Immutable
data class TrustPillar(
    val id: String,
    @StringRes val titleRes: Int,
    @StringRes val subtitleRes: Int,
    @StringRes val descriptionRes: Int,
    val icon: ImageVector,
    @StringRes val badgeRes: Int,
    val bulletPoints: List<Int>
)

/**
 * Data model representing a frequently asked privacy/trust question.
 */
@Immutable
data class FaqItem(
    val id: String,
    @StringRes val questionRes: Int,
    @StringRes val answerRes: Int
)

/**
 * Trust & security contact constants.
 */
object HelpScreenDefaults {
    const val SECURITY_EMAIL = "security@agentdesk.local"
    const val ACKNOWLEDGMENT_SLA_HOURS = 48
    const val PATCH_SLA_DAYS = 14

    val TRUST_PILLARS = listOf(
        TrustPillar(
            id = "zero_egress",
            titleRes = R.string.help_zero_egress_title,
            subtitleRes = R.string.help_zero_egress_subtitle,
            descriptionRes = R.string.help_zero_egress_desc,
            icon = Icons.Default.CloudOff,
            badgeRes = R.string.help_badge_zero_egress,
            bulletPoints = listOf(
                R.string.help_zero_egress_bullet1,
                R.string.help_zero_egress_bullet2,
                R.string.help_zero_egress_bullet3
            )
        ),
        TrustPillar(
            id = "audit_trail",
            titleRes = R.string.help_audit_trail_title,
            subtitleRes = R.string.help_audit_trail_subtitle,
            descriptionRes = R.string.help_audit_trail_desc,
            icon = Icons.Default.History,
            badgeRes = R.string.help_badge_audit,
            bulletPoints = listOf(
                R.string.help_audit_trail_bullet1,
                R.string.help_audit_trail_bullet2,
                R.string.help_audit_trail_bullet3
            )
        ),
        TrustPillar(
            id = "vault_backup",
            titleRes = R.string.help_vault_title,
            subtitleRes = R.string.help_vault_subtitle,
            descriptionRes = R.string.help_vault_desc,
            icon = Icons.Default.Lock,
            badgeRes = R.string.help_badge_vault,
            bulletPoints = listOf(
                R.string.help_vault_bullet1,
                R.string.help_vault_bullet2,
                R.string.help_vault_bullet3
            )
        )
    )

    val FAQ_ITEMS = listOf(
        FaqItem(
            id = "faq_silent_actions",
            questionRes = R.string.help_faq_q1,
            answerRes = R.string.help_faq_a1
        ),
        FaqItem(
            id = "faq_offline_ai",
            questionRes = R.string.help_faq_q2,
            answerRes = R.string.help_faq_a2
        ),
        FaqItem(
            id = "faq_verify_zero_egress",
            questionRes = R.string.help_faq_q3,
            answerRes = R.string.help_faq_a3
        ),
        FaqItem(
            id = "faq_app_lock",
            questionRes = R.string.help_faq_q4,
            answerRes = R.string.help_faq_a4
        ),
        FaqItem(
            id = "faq_sideloaded_models",
            questionRes = R.string.help_faq_q5,
            answerRes = R.string.help_faq_a5
        )
    )
}

/**
 * HelpScreen — In-App Help & Trust Guide UI.
 *
 * Explains:
 * 1. Zero-Cloud Egress Architecture (0 network permissions, local-only inference)
 * 2. Cryptographic Audit Trail (tamper-evident Room logging, HMAC-SHA256, PII redaction)
 * 3. Encrypted Vault Backup (AES-256-GCM authenticated encryption, 600k PBKDF2)
 * 4. Security Contact & Responsible Disclosure (security@agentdesk.local, 48h SLA)
 * 5. Interactive Trust FAQ with accessibility semantics & min 48dp targets
 */
@Composable
fun HelpScreen(
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Navigate back from Help and Trust Guide"
                    )
                }
                Spacer(Modifier.width(8.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.help_screen_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() }
                )
                Text(
                    text = stringResource(R.string.help_screen_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        // Trust Badges Overview Row
        TrustBadgesRow()

        // Trust Pillars
        HelpScreenDefaults.TRUST_PILLARS.forEach { pillar ->
            TrustPillarCard(pillar = pillar)
        }

        // Security Contact Card
        SecurityContactCard()

        // FAQ Section
        TrustFaqSection(items = HelpScreenDefaults.FAQ_ITEMS)
    }
}

@Composable
private fun TrustBadgesRow() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                contentDescription = "Security and trust badges: Zero Cloud Egress, Local SLM Only, HMAC-SHA256 Audit, AES-256-GCM Vault"
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        TrustBadgeChip(
            label = stringResource(R.string.help_badge_zero_egress),
            icon = Icons.Default.CloudOff,
            modifier = Modifier.weight(1f)
        )
        TrustBadgeChip(
            label = stringResource(R.string.help_badge_local_ai),
            icon = Icons.Default.SmartToy,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun TrustBadgeChip(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.defaultMinSize(minHeight = 40.dp),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 2.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun TrustPillarCard(
    pillar: TrustPillar,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = pillar.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(pillar.titleRes),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(pillar.subtitleRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Text(
                text = stringResource(pillar.descriptionRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Bullet points
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                pillar.bulletPoints.forEach { bulletRes ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .size(16.dp)
                                .padding(top = 2.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(bulletRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SecurityContactCard(
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(28.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = stringResource(R.string.help_security_contact_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.help_security_contact_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Text(
                text = stringResource(R.string.help_security_contact_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Contact Email Info Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Email,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = stringResource(R.string.help_security_email_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = HelpScreenDefaults.SECURITY_EMAIL,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // SLA Info Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Timer,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = stringResource(R.string.help_security_sla_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = stringResource(R.string.help_security_sla_value),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
fun TrustFaqSection(
    items: List<FaqItem>,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.help_faq_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .padding(vertical = 4.dp)
                .semantics { heading() }
        )

        items.forEach { faq ->
            FaqItemCard(faq = faq)
        }
    }
}

@Composable
private fun FaqItemCard(
    faq: FaqItem,
    modifier: Modifier = Modifier
) {
    var expanded by rememberSaveable { mutableStateOf(false) }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .semantics {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
                role = Role.Button
            },
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(faq.questionRes),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse question" else "Expand question",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        text = stringResource(faq.answerRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
