package com.agentdesk.feature.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.model.ConsentState
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.ConsentDao
import com.agentdesk.core.persistence.dao.CustomRuleDao
import com.agentdesk.core.persistence.dao.KnowledgeDao
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.persistence.db.AgentDeskDatabase
import com.agentdesk.core.persistence.entity.ConsentRecordEntity
import com.agentdesk.core.persistence.entity.CustomRuleEntity
import com.agentdesk.core.persistence.entity.NoteEntity
import com.agentdesk.core.security.AppLockManager
import com.agentdesk.core.security.VaultBackupManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject

typealias RulePolicyDecision = PolicyDecision

/**
 * Result of evaluating a rule test preview query.
 *
 * @param matched Whether any custom or built-in intent rule matched the phrase.
 * @param matchedIntent The dot-separated intent name (e.g. "system.set_alarm") or null if unmatched.
 * @param targetParameters Extracted or mapped target parameters (entities/slots).
 * @param riskLevel Evaluated RiskLevel (LOW, MEDIUM, HIGH, CRITICAL) or null if unmatched.
 * @param policyDecision Evaluated PolicyDecision (ALLOW, CONFIRM, REJECT).
 * @param reason Human-readable explanation of why this decision was reached.
 */
@Immutable
data class RuleTestResult(
    val matched: Boolean,
    val matchedIntent: String? = null,
    val targetParameters: Map<String, String> = emptyMap(),
    val riskLevel: RiskLevel? = null,
    val policyDecision: RulePolicyDecision = RulePolicyDecision.REJECT,
    val reason: String? = null
) {
    val intent: String? get() = matchedIntent
    val parameters: Map<String, String> get() = targetParameters
}

/**
 * SettingsViewModel — wires real controls:
 * - App lock enable/disable via [AppLockManager]
 * - Consent records via [ConsentDao] (one record per ConsentKeys entry)
 * - "Delete all local data" clears notes, documents, chunks (FTS4 is
 *   content-synced), knowledge sources, shared items, and the audit log
 *   atomically inside one database transaction.
 * - Authenticated AES-256-GCM encrypted vault export & restore via [VaultBackupManager]
 * - Custom keyword-triggered user rules via [RuleEngine]
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val appLockManager: AppLockManager?,
    private val agentDeskDatabase: AgentDeskDatabase?,
    private val consentDao: ConsentDao?,
    private val noteDao: NoteDao?,
    private val knowledgeDao: KnowledgeDao?,
    private val auditDao: AuditDao?,
    private val vaultBackupManager: VaultBackupManager?,
    private val customRuleDao: CustomRuleDao? = null,
    private val ruleEngine: RuleEngine
) : ViewModel() {

    @Suppress("UNUSED_PARAMETER")
    constructor(ruleEngine: RuleEngine, policyEngine: PolicyEngine? = null) : this(
        appLockManager = null,
        agentDeskDatabase = null,
        consentDao = null,
        noteDao = null,
        knowledgeDao = null,
        auditDao = null,
        vaultBackupManager = null,
        customRuleDao = null,
        ruleEngine = ruleEngine
    )

    private val _appLockEnabled = MutableStateFlow(appLockManager?.isLockEnabled() ?: false)
    val appLockEnabled: StateFlow<Boolean> = _appLockEnabled.asStateFlow()

    private val _customRules = MutableStateFlow(ruleEngine.getCustomRules())
    val customRules: StateFlow<List<RuleEngine.CustomRule>> = _customRules.asStateFlow()

    private val _vaultStatusMessage = MutableStateFlow<String?>(null)
    val vaultStatusMessage: StateFlow<String?> = _vaultStatusMessage.asStateFlow()

    private val _testRulePhrase = MutableStateFlow("")
    val testRulePhrase: StateFlow<String> = _testRulePhrase.asStateFlow()

    private val _testRuleResult = MutableStateFlow<RuleTestResult?>(null)
    val testRuleResult: StateFlow<RuleTestResult?> = _testRuleResult.asStateFlow()

    init {
        if (customRuleDao != null) {
            viewModelScope.launch {
                customRuleDao.observeAll().collect { entities ->
                    val rules = entities.map { entity ->
                        RuleEngine.CustomRule(
                            id = entity.id,
                            triggerPhrase = entity.triggerPhrase,
                            intentName = entity.intentName,
                            targetAppOrPackage = entity.targetAppOrPackage,
                            defaultParameters = parseParametersJson(entity.defaultParametersJson)
                        )
                    }
                    ruleEngine.clearCustomRules()
                    ruleEngine.hydrate(rules)
                    _customRules.value = ruleEngine.getCustomRules()
                    if (_testRulePhrase.value.isNotBlank()) {
                        _testRuleResult.value = testRule(_testRulePhrase.value)
                    }
                }
            }
        }
    }

    /** All consent records, newest update first. */
    val consents: Flow<List<ConsentRecordEntity>> = consentDao?.observeAll() ?: kotlinx.coroutines.flow.emptyFlow()

    fun enableAppLock(pin: String) {
        viewModelScope.launch {
            appLockManager?.enableLock(pin)
            _appLockEnabled.value = true
        }
    }

    fun disableAppLock() {
        viewModelScope.launch {
            appLockManager?.disableLock()
            _appLockEnabled.value = false
        }
    }

    /** Upserts a consent record for [key] as GRANTED or REVOKED. */
    fun setConsent(key: String, granted: Boolean) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            consentDao?.upsert(
                ConsentRecordEntity(
                    consentKey = key,
                    state = if (granted) ConsentState.GRANTED else ConsentState.REVOKED,
                    grantedAt = if (granted) now else null,
                    revokedAt = if (!granted) now else null,
                    updatedAt = now
                )
            )
        }
    }

    /** Destructive: clears all local knowledge, notes, and audit data. Requires prior user confirmation. */
    fun deleteAllLocalData() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val db = agentDeskDatabase ?: return@withContext
                db.withTransaction {
                    knowledgeDao?.deleteAllChunks()
                    knowledgeDao?.deleteAllDocuments()
                    knowledgeDao?.deleteAllSources()
                    knowledgeDao?.deleteAllSharedItems()
                    noteDao?.deleteAll()
                    auditDao?.deleteAll()
                    customRuleDao?.deleteAll()
                }
                ruleEngine.clearCustomRules()
                _customRules.value = emptyList()
            }
        }
    }

    // ─── Custom Rules Builder & Test Preview ──────────────────────────────────

    fun addCustomRule(triggerPhrase: String, intentName: String, targetAppOrPackage: String? = null) {
        val rule = RuleEngine.CustomRule(
            triggerPhrase = triggerPhrase.trim(),
            intentName = intentName.trim(),
            targetAppOrPackage = targetAppOrPackage?.trim()?.ifBlank { null }
        )
        ruleEngine.registerCustomRule(rule)
        _customRules.value = ruleEngine.getCustomRules()
        if (_testRulePhrase.value.isNotBlank()) {
            _testRuleResult.value = testRule(_testRulePhrase.value)
        }
        if (customRuleDao != null) {
            viewModelScope.launch {
                val paramsJson = if (rule.defaultParameters.isNotEmpty()) {
                    JSONObject(rule.defaultParameters).toString()
                } else {
                    "{}"
                }
                customRuleDao.insert(
                    CustomRuleEntity(
                        id = rule.id,
                        triggerPhrase = rule.triggerPhrase,
                        intentName = rule.intentName,
                        targetAppOrPackage = rule.targetAppOrPackage,
                        defaultParametersJson = paramsJson,
                        createdAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    fun removeCustomRule(ruleId: String) {
        ruleEngine.removeCustomRule(ruleId)
        _customRules.value = ruleEngine.getCustomRules()
        if (_testRulePhrase.value.isNotBlank()) {
            _testRuleResult.value = testRule(_testRulePhrase.value)
        }
        if (customRuleDao != null) {
            viewModelScope.launch {
                customRuleDao.deleteById(ruleId)
            }
        }
    }

    fun updateTestRulePhrase(phrase: String) {
        _testRulePhrase.value = phrase
        _testRuleResult.value = if (phrase.isNotBlank()) testRule(phrase) else null
    }

    /**
     * Evaluates a test phrase against custom and built-in rules, returning the matched intent,
     * target parameters, evaluated risk level, and policy decision (ALLOW / CONFIRM / REJECT).
     *
     * @param phrase User-entered phrase to test.
     * @param candidateRule Optional unsaved custom rule to test before persisting.
     */
    fun testRule(
        phrase: String,
        candidateRule: RuleEngine.CustomRule? = null
    ): RuleTestResult {
        val trimmed = phrase.trim()
        if (trimmed.isBlank()) {
            return RuleTestResult(
                matched = false,
                matchedIntent = null,
                targetParameters = emptyMap(),
                riskLevel = null,
                policyDecision = RulePolicyDecision.REJECT,
                reason = "Input phrase is empty"
            )
        }

        // 1. Check candidate rule first if provided (test preview before saving)
        var matchedRuleResult: com.agentdesk.agent.rule.RuleResult? = null
        if (candidateRule != null) {
            val trigger = candidateRule.triggerPhrase.trim().lowercase()
            if (trigger.isNotEmpty() && trimmed.lowercase().contains(trigger)) {
                val entities = candidateRule.defaultParameters.toMutableMap()
                val targetApp = candidateRule.targetAppOrPackage
                if (targetApp != null) {
                    entities["app"] = targetApp
                    entities["package"] = targetApp
                }
                matchedRuleResult = com.agentdesk.agent.rule.RuleResult(candidateRule.intentName, entities, 1.0f)
            }
        }

        // 2. Evaluate against registered custom rules & built-in pattern rules
        val result = matchedRuleResult ?: ruleEngine.evaluate(trimmed)
        if (result == null) {
            return RuleTestResult(
                matched = false,
                matchedIntent = null,
                targetParameters = emptyMap(),
                riskLevel = null,
                policyDecision = RulePolicyDecision.REJECT,
                reason = "No matching intent rule found"
            )
        }

        // 3. Determine evaluated risk & policy decision
        val intent = result.intentName
        val risk = PolicyEngine.determineRisk(intent, result.entities)
        val decision = PolicyEngine.evaluateDecision(intent, result.entities)
        val reason = when (decision) {
            RulePolicyDecision.REJECT -> "Forbidden intent: $intent"
            RulePolicyDecision.CONFIRM -> "High-risk intent requires user confirmation ($risk)"
            RulePolicyDecision.ALLOW -> "Permitted for automatic execution ($risk)"
        }

        return RuleTestResult(
            matched = true,
            matchedIntent = intent,
            targetParameters = result.entities,
            riskLevel = risk,
            policyDecision = decision,
            reason = reason
        )
    }

    // ─── Encrypted Vault Backup & Restore ──────────────────────────────────────

    fun exportVault(password: String, outputStream: OutputStream, onComplete: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val notes = noteDao?.observeAll()?.first() ?: emptyList()
                    val rules = ruleEngine.getCustomRules()

                    val json = JSONObject()
                    json.put("format", "agentdesk_vault")
                    json.put("version", 1)
                    json.put("exportedAt", System.currentTimeMillis())

                    val notesArray = JSONArray()
                    for (note in notes) {
                        val n = JSONObject()
                        n.put("id", note.id)
                        n.put("title", note.title)
                        n.put("body", note.body)
                        n.put("createdAt", note.createdAt)
                        notesArray.put(n)
                    }
                    json.put("notes", notesArray)

                    val rulesArray = JSONArray()
                    for (rule in rules) {
                        val r = JSONObject()
                        r.put("id", rule.id)
                        r.put("triggerPhrase", rule.triggerPhrase)
                        r.put("intentName", rule.intentName)
                        r.put("targetApp", rule.targetAppOrPackage ?: "")
                        rulesArray.put(r)
                    }
                    json.put("customRules", rulesArray)

                    val payloadBytes = json.toString().toByteArray(Charsets.UTF_8)
                    val backupManager = vaultBackupManager ?: throw IllegalStateException("VaultBackupManager unavailable")
                    val encryptedBytes = backupManager.encryptVault(payloadBytes, password.toCharArray())
                    outputStream.use { it.write(encryptedBytes) }
                }
                _vaultStatusMessage.value = "Vault exported successfully."
                onComplete(true, "Vault exported successfully.")
            } catch (e: Exception) {
                _vaultStatusMessage.value = "Export failed: ${e.message}"
                onComplete(false, e.message ?: "Export failed")
            }
        }
    }

    fun importVault(password: String, inputStream: InputStream, onComplete: (Boolean, String) -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val backupManager = vaultBackupManager ?: throw IllegalStateException("VaultBackupManager unavailable")
                    val vaultBytes = inputStream.use { it.readBytes() }
                    val decryptedBytes = backupManager.decryptVault(vaultBytes, password.toCharArray())
                    val json = JSONObject(String(decryptedBytes, Charsets.UTF_8))

                    val notesArray = json.optJSONArray("notes")
                    if (notesArray != null && noteDao != null) {
                        for (i in 0 until notesArray.length()) {
                            val n = notesArray.getJSONObject(i)
                            noteDao.insert(
                                NoteEntity(
                                    id = n.getString("id"),
                                    title = n.getString("title"),
                                    body = n.getString("body"),
                                    createdAt = n.getLong("createdAt")
                                )
                            )
                        }
                    }

                    val rulesArray = json.optJSONArray("customRules")
                    if (rulesArray != null) {
                        for (i in 0 until rulesArray.length()) {
                            val r = rulesArray.getJSONObject(i)
                            val targetApp = r.optString("targetApp").ifBlank { null }
                            val rule = RuleEngine.CustomRule(
                                id = r.getString("id"),
                                triggerPhrase = r.getString("triggerPhrase"),
                                intentName = r.getString("intentName"),
                                targetAppOrPackage = targetApp
                            )
                            ruleEngine.registerCustomRule(rule)
                            customRuleDao?.insert(
                                CustomRuleEntity(
                                    id = rule.id,
                                    triggerPhrase = rule.triggerPhrase,
                                    intentName = rule.intentName,
                                    targetAppOrPackage = rule.targetAppOrPackage,
                                    defaultParametersJson = "{}",
                                    createdAt = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
                _customRules.value = ruleEngine.getCustomRules()
                _vaultStatusMessage.value = "Vault restored successfully."
                onComplete(true, "Vault restored successfully.")
            } catch (e: SecurityException) {
                _vaultStatusMessage.value = "Restore failed: Invalid password or corrupted vault"
                onComplete(false, "Invalid password or corrupted vault")
            } catch (e: Exception) {
                _vaultStatusMessage.value = "Restore failed: ${e.message}"
                onComplete(false, e.message ?: "Restore failed")
            }
        }
    }

    fun clearVaultStatusMessage() {
        _vaultStatusMessage.value = null
    }

    private fun parseParametersJson(jsonStr: String): Map<String, String> {
        return try {
            val json = JSONObject(jsonStr)
            val map = mutableMapOf<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                map[key] = json.optString(key, "")
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
