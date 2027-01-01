package com.agentdesk.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.agentdesk.agent.rule.RuleEngine

@Composable
internal fun CustomRulesCard(
    customRules: List<RuleEngine.CustomRule>,
    onAddRuleClick: () -> Unit,
    onRemoveRule: (String) -> Unit
) {
    Text(
        text = stringResource(R.string.settings_custom_rules_title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() }
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.settings_custom_rules_subtitle),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = onAddRuleClick,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        Icons.Default.AddCircle,
                        contentDescription = stringResource(R.string.settings_custom_rules_add),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            if (customRules.isEmpty()) {
                Text(
                    text = stringResource(R.string.settings_custom_rules_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                customRules.forEach { rule ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "\"${rule.triggerPhrase}\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "-> ${rule.intentName}${if (rule.targetAppOrPackage != null) " (${rule.targetAppOrPackage})" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(
                            onClick = { onRemoveRule(rule.id) },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = stringResource(R.string.settings_custom_rules_delete_content_desc, rule.triggerPhrase),
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AuditLogExpandableCard(
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Card(
        onClick = onToggle,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
                role = Role.Button
            }
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.History,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_audit_log_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = stringResource(R.string.settings_audit_log_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) {
                    stringResource(R.string.settings_audit_log_collapse)
                } else {
                    stringResource(R.string.settings_audit_log_expand)
                },
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
    if (expanded) {
        AuditScreen(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 450.dp)
        )
    }
}

@Composable
internal fun HelpGuideExpandableCard(
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Card(
        onClick = onToggle,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
                role = Role.Button
            }
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Help,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.settings_help_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.settings_help_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (expanded) {
                    stringResource(R.string.settings_help_collapse)
                } else {
                    stringResource(R.string.settings_help_expand)
                },
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
    if (expanded) {
        HelpScreen()
    }
}

@Composable
internal fun AddRuleDialog(
    onConfirm: (String, String, String?) -> Unit,
    onTestCandidate: ((String, RuleEngine.CustomRule) -> RuleTestResult)? = null,
    onDismiss: () -> Unit
) {
    var trigger by rememberSaveable { mutableStateOf("") }
    var intent by rememberSaveable { mutableStateOf("app.open") }
    var targetApp by rememberSaveable { mutableStateOf("") }
    var previewQuery by rememberSaveable { mutableStateOf("") }

    val candidate = remember(trigger, intent, targetApp) {
        RuleEngine.CustomRule(
            triggerPhrase = trigger.trim(),
            intentName = intent.trim(),
            targetAppOrPackage = targetApp.trim().ifBlank { null }
        )
    }

    val previewResult = remember(previewQuery, trigger, candidate) {
        val queryToTest = previewQuery.ifBlank { trigger }
        if (queryToTest.isNotBlank() && onTestCandidate != null) {
            onTestCandidate(queryToTest, candidate)
        } else {
            null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.settings_add_rule_dialog_title),
                modifier = Modifier.semantics { heading() }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = trigger,
                    onValueChange = { trigger = it },
                    label = { Text(stringResource(R.string.settings_add_rule_trigger_label)) },
                    placeholder = { Text(stringResource(R.string.settings_add_rule_trigger_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = intent,
                    onValueChange = { intent = it },
                    label = { Text(stringResource(R.string.settings_add_rule_intent_label)) },
                    placeholder = { Text(stringResource(R.string.settings_add_rule_intent_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = targetApp,
                    onValueChange = { targetApp = it },
                    label = { Text(stringResource(R.string.settings_add_rule_target_label)) },
                    placeholder = { Text(stringResource(R.string.settings_add_rule_target_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = previewQuery,
                    onValueChange = { previewQuery = it },
                    label = { Text("Test Trigger Preview") },
                    placeholder = { Text(if (trigger.isNotBlank()) "Preview: '$trigger'" else "Type phrase to test") },
                    singleLine = true,
                    leadingIcon = {
                        Icon(Icons.Default.Science, contentDescription = null, modifier = Modifier.size(18.dp))
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                if (previewResult != null && (trigger.isNotBlank() || previewQuery.isNotBlank())) {
                    RulePreviewDecisionBanner(
                        result = previewResult,
                        compact = true
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(trigger, intent, targetApp.ifBlank { null }) },
                enabled = trigger.isNotBlank() && intent.isNotBlank(),
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(stringResource(R.string.settings_add_rule_save)) }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) { Text(stringResource(R.string.settings_cancel)) }
        }
    )
}

/**
 * UI Test Preview Card allowing users to type a phrase and see real-time matching
 * (intent, target parameters, evaluated risk level, and policy decision) before saving.
 */
@Composable
fun RuleTestPreviewCard(
    testPhrase: String,
    testResult: RuleTestResult?,
    onPhraseChange: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Science,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = stringResource(R.string.settings_rule_preview_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() }
                    )
                    Text(
                        text = "Test command phrases in real-time against rules & safety policies",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = testPhrase,
                onValueChange = onPhraseChange,
                label = { Text(stringResource(R.string.settings_rule_preview_prompt)) },
                placeholder = { Text("e.g. flight status, set alarm at 7am, call mom") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                trailingIcon = {
                    if (testPhrase.isNotEmpty()) {
                        IconButton(
                            onClick = { onPhraseChange("") },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear phrase")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (testPhrase.isBlank()) {
                Text(
                    text = "Type any command phrase above to preview intent matching, target parameters, evaluated risk level, and policy decision.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (testResult != null) {
                RulePreviewDecisionBanner(result = testResult, compact = false)
            }
        }
    }
}

@Composable
private fun RulePreviewDecisionBanner(
    result: RuleTestResult,
    compact: Boolean
) {
    val bgColor = when (result.policyDecision) {
        RulePolicyDecision.ALLOW -> MaterialTheme.colorScheme.primaryContainer
        RulePolicyDecision.CONFIRM -> MaterialTheme.colorScheme.tertiaryContainer
        RulePolicyDecision.REJECT -> MaterialTheme.colorScheme.errorContainer
    }
    val fgColor = when (result.policyDecision) {
        RulePolicyDecision.ALLOW -> MaterialTheme.colorScheme.primary
        RulePolicyDecision.CONFIRM -> MaterialTheme.colorScheme.tertiary
        RulePolicyDecision.REJECT -> MaterialTheme.colorScheme.error
    }
    val icon = when (result.policyDecision) {
        RulePolicyDecision.ALLOW -> Icons.Default.CheckCircle
        RulePolicyDecision.CONFIRM -> Icons.Default.Warning
        RulePolicyDecision.REJECT -> Icons.Default.Block
    }
    val previewDesc = "Policy decision: ${result.policyDecision.name}. Matched intent: ${result.matchedIntent ?: "None"}."

    Surface(
        shape = MaterialTheme.shapes.small,
        color = bgColor.copy(alpha = if (compact) 0.5f else 0.4f),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                if (!compact) contentDescription = previewDesc
            }
    ) {
        Column(
            modifier = Modifier.padding(if (compact) 8.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(if (compact) 16.dp else 20.dp), tint = fgColor)
                Text(
                    text = if (compact) {
                        "Preview: ${result.policyDecision.name} (Risk: ${result.riskLevel?.name ?: "N/A"})"
                    } else {
                        "Policy Decision: ${result.policyDecision.name}"
                    },
                    style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge,
                    fontWeight = if (compact) FontWeight.Bold else FontWeight.Normal,
                    color = if (compact) MaterialTheme.colorScheme.onSurface else fgColor
                )
                if (!compact && result.riskLevel != null) {
                    Spacer(Modifier.weight(1f))
                    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)) {
                        Text(
                            text = "Risk: ${result.riskLevel.name}",
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            if (compact) {
                Text(
                    text = "Matched: ${result.matchedIntent ?: "None"}${if (result.targetParameters.isNotEmpty()) " " + result.targetParameters else ""}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = "Matched Intent: ", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(text = result.matchedIntent ?: "None (Unmatched)", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                }
                if (result.targetParameters.isNotEmpty()) {
                    Text(
                        text = "Target Parameters: ${result.targetParameters.entries.joinToString { "${it.key}=${it.value}" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                result.reason?.let { reason ->
                    Text(text = reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
