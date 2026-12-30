package com.agentdesk.feature.settings

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.agentdesk.agent.policy.PolicyDecision
import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.agent.rule.RuleEngine
import com.agentdesk.core.common.di.IoDispatcher
import com.agentdesk.core.common.model.ConsentState
import com.agentdesk.core.common.model.RamCapabilityProfile
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.device.DeviceProfiler
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.dao.CapturedMessageDao
import com.agentdesk.core.persistence.dao.ConsentDao
import com.agentdesk.core.persistence.dao.CustomRuleDao
import com.agentdesk.core.persistence.dao.KnowledgeDao
import com.agentdesk.core.persistence.cleaner.UserDataCleaner
import com.agentdesk.core.persistence.dao.NoteDao
import com.agentdesk.core.persistence.entity.ConsentRecordEntity
import com.agentdesk.core.persistence.entity.CustomRuleEntity
import com.agentdesk.core.persistence.entity.NoteEntity
import com.agentdesk.core.security.AppLockManager
import com.agentdesk.core.security.VaultBackupManager
import com.agentdesk.core.settings.repository.SuperAgentPreferencesRepository
import com.agentdesk.tools.notification.NotificationReplyRegistry
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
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
    private val consentDao: ConsentDao?,
    private val noteDao: NoteDao?,
    private val knowledgeDao: KnowledgeDao?,
    private val auditDao: AuditDao?,
    private val vaultBackupManager: VaultBackupManager?,
    private val ruleEngine: RuleEngine,
    private val userDataCleaner: UserDataCleaner? = null,
    private val customRuleDao: CustomRuleDao? = null,
    private val superAgentPreferencesRepository: SuperAgentPreferencesRepository? = null,
    private val capturedMessageDao: CapturedMessageDao? = null,
    private val deviceProfiler: DeviceProfiler? = null,
    private val notificationReplyRegistry: NotificationReplyRegistry? = null,
    @ApplicationContext private val appContext: Context? = null,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

    fun currentRamCapabilityProfile(): RamCapabilityProfile? =
        deviceProfiler?.ramCapabilityProfile()

    @Suppress("UNUSED_PARAMETER")
    constructor(ruleEngine: RuleEngine, policyEngine: PolicyEngine? = null) : this(
        appLockManager = null,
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

    val notificationCaptureEnabled: StateFlow<Boolean> =
        (superAgentPreferencesRepository?.notificationCaptureEnabled ?: flowOf(false))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val enabledMessagingPackages: StateFlow<Set<String>> =
        (superAgentPreferencesRepository?.enabledMessagingPackages ?: flowOf(emptySet()))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val callScreeningEnabled: StateFlow<Boolean> =
        (superAgentPreferencesRepository?.callScreeningEnabled ?: flowOf(false))
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    init {
        if (appLockManager != null) {
            viewModelScope.launch {
                appLockManager.isLockEnabledFlow.collect { enabled ->
                    _appLockEnabled.value = enabled
                }
            }
        }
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

    /** Destructive: clears all local knowledge, notes, preferences, lock state, quarantine, and audit data. Requires prior user confirmation. */
    fun deleteAllLocalData() {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                userDataCleaner?.clearAllUserData()
                superAgentPreferencesRepository?.clearAll()
                appLockManager?.disableLock()
                appContext?.cacheDir?.let { cache ->
                    File(cache, "ingest_quarantine").deleteRecursively()
                }
                notificationReplyRegistry?.clear()
                ruleEngine.clearCustomRules()
                _customRules.value = emptyList()
                _appLockEnabled.value = false
            }
        }
    }

    fun setNotificationCaptureEnabled(enabled: Boolean) {
        viewModelScope.launch {
            superAgentPreferencesRepository?.setNotificationCaptureEnabled(enabled)
        }
    }

    fun setMessagingPackageEnabled(packageName: String, enabled: Boolean) {
        viewModelScope.launch {
            superAgentPreferencesRepository?.setMessagingPackageEnabled(packageName, enabled)
        }
    }

    fun setCallScreeningEnabled(enabled: Boolean) {
        viewModelScope.launch {
            superAgentPreferencesRepository?.setCallScreeningEnabled(enabled)
        }
    }

    fun purgeCapturedMessages() {
        viewModelScope.launch {
            withContext(ioDispatcher) {
                capturedMessageDao?.deleteAll()
            }
            _vaultStatusMessage.value = "Captured notification messages purged."
        }
    }

    // ─── Custom Rules Builder & Test Preview ──────────────────────────────────

    fun addCustomRule(triggerPhrase: String, intentName: String, targetAppOrPackage: String? = null) {
        val normalizedIntent = intentName.trim()
        if (normalizedIntent in PolicyEngine.FORBIDDEN_INTENTS) {
            _vaultStatusMessage.value = "Forbidden intent '$normalizedIntent' cannot be added as a custom rule."
            return
        }
        val rule = RuleEngine.CustomRule(
            triggerPhrase = triggerPhrase.trim(),
            intentName = normalizedIntent,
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
                    Json.encodeToString(rule.defaultParameters)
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
                withContext(ioDispatcher) {
                    val notes = noteDao?.observeAll()?.first() ?: emptyList()
                    val rules = ruleEngine.getCustomRules()

                    val json = buildJsonObject {
                        put("format", "agentdesk_vault")
                        put("version", 1)
                        put("exportedAt", System.currentTimeMillis())
                        put(
                            "notes",
                            buildJsonArray {
                                for (note in notes) {
                                    add(
                                        buildJsonObject {
                                            put("id", note.id)
                                            put("title", note.title)
                                            put("body", note.body)
                                            put("createdAt", note.createdAt)
                                        }
                                    )
                                }
                            }
                        )
                        put(
                            "customRules",
                            buildJsonArray {
                                for (rule in rules) {
                                    add(
                                        buildJsonObject {
                                            put("id", rule.id)
                                            put("triggerPhrase", rule.triggerPhrase)
                                            put("intentName", rule.intentName)
                                            put("targetApp", rule.targetAppOrPackage ?: "")
                                            put(
                                                "defaultParameters",
                                                buildJsonObject {
                                                    rule.defaultParameters.forEach { (k, v) -> put(k, v) }
                                                }
                                            )
                                        }
                                    )
                                }
                            }
                        )
                    }

                    val payloadBytes = json.toString().toByteArray(Charsets.UTF_8)
                    val backupManager = vaultBackupManager ?: throw IllegalStateException("VaultBackupManager unavailable")
                    val passwordChars = password.toCharArray()
                    try {
                        outputStream.use { out ->
                            backupManager.encryptVaultStream(
                                inputStream = ByteArrayInputStream(payloadBytes),
                                outputStream = out,
                                password = passwordChars
                            )
                        }
                    } finally {
                        passwordChars.fill('\u0000')
                    }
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
                withContext(ioDispatcher) {
                    val backupManager = vaultBackupManager ?: throw IllegalStateException("VaultBackupManager unavailable")
                    val decryptedOut = ByteArrayOutputStream()
                    val passwordChars = password.toCharArray()
                    try {
                        inputStream.use { inStream ->
                            backupManager.decryptVaultStream(
                                inputStream = inStream,
                                outputStream = decryptedOut,
                                password = passwordChars
                            )
                        }
                    } finally {
                        passwordChars.fill('\u0000')
                    }
                    val json = Json.parseToJsonElement(String(decryptedOut.toByteArray(), Charsets.UTF_8)).jsonObject

                    val notesArray = json["notes"]?.jsonArray
                    if (notesArray != null && noteDao != null) {
                        for (element in notesArray) {
                            val n = element.jsonObject
                            noteDao.insert(
                                NoteEntity(
                                    id = n.getValue("id").jsonPrimitive.content,
                                    title = n.getValue("title").jsonPrimitive.content,
                                    body = n.getValue("body").jsonPrimitive.content,
                                    createdAt = n.getValue("createdAt").jsonPrimitive.long
                                )
                            )
                        }
                    }

                    val rulesArray = json["customRules"]?.jsonArray
                    if (rulesArray != null) {
                        for (element in rulesArray) {
                            val r = element.jsonObject
                            val targetApp = r["targetApp"]?.jsonPrimitive?.contentOrNull?.ifBlank { null }
                            val defaultParamsObj = r["defaultParameters"] as? JsonObject
                            val defaultParams = if (defaultParamsObj != null) {
                                defaultParamsObj.mapValues { (_, v) -> v.jsonPrimitive.contentOrNull ?: "" }
                            } else {
                                val paramsJsonStr = r["defaultParametersJson"]?.jsonPrimitive?.contentOrNull.orEmpty()
                                if (paramsJsonStr.isNotBlank()) parseParametersJson(paramsJsonStr) else emptyMap()
                            }
                            val intentName = r.getValue("intentName").jsonPrimitive.content
                            if (intentName in PolicyEngine.FORBIDDEN_INTENTS) {
                                throw SecurityException("Forbidden intent '$intentName' cannot be imported from vault")
                            }
                            val rule = RuleEngine.CustomRule(
                                id = r.getValue("id").jsonPrimitive.content,
                                triggerPhrase = r.getValue("triggerPhrase").jsonPrimitive.content,
                                intentName = intentName,
                                targetAppOrPackage = targetApp,
                                defaultParameters = defaultParams
                            )
                            ruleEngine.registerCustomRule(rule)
                            val paramsJson = if (defaultParams.isNotEmpty()) {
                                Json.encodeToString(defaultParams)
                            } else {
                                "{}"
                            }
                            customRuleDao?.insert(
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
            val obj = Json.parseToJsonElement(jsonStr).jsonObject
            obj.mapValues { (_, value) -> value.jsonPrimitive.contentOrNull ?: "" }
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
