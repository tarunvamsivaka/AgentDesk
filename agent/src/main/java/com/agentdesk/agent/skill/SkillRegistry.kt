package com.agentdesk.agent.skill

import com.agentdesk.agent.policy.PolicyEngine
import com.agentdesk.core.persistence.dao.AuditDao
import com.agentdesk.core.persistence.entity.AuditEventEntity
import com.agentdesk.core.common.model.RiskLevel
import com.agentdesk.core.security.Redactor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Activation state of a registered skill.
 */
enum class SkillState { ACTIVE, REVOKED }

/**
 * A registered skill entry held by [SkillRegistry].
 */
data class RegistryEntry(
    val manifest: SkillManifest,
    val grantedPermissions: Set<SkillPermission>,
    val state: SkillState,
    val registeredAt: Long = System.currentTimeMillis()
)

/**
 * Outcome of a [SkillRegistry.register] call.
 */
sealed class RegistrationResult {
    data class Registered(val skillId: String) : RegistrationResult()
    data class Rejected(val reason: String) : RegistrationResult()
    data class Updated(val skillId: String, val previousVersion: String) : RegistrationResult()
}

/**
 * Manages the lifecycle of on-device skills.
 *
 * Responsibilities:
 * - Validating and registering new skill packages.
 * - Enforcing the allowed permission grant set (skills can only receive a subset of
 *   what they declared; the user may further restrict grants at activation time).
 * - Creating [SkillSandbox] instances for active skills.
 * - Revoking skills and auditing all lifecycle events.
 *
 * All state is in-memory in this reference implementation; a production version
 * would persist [RegistryEntry] in Room (behind [AuditDao] invariant).
 *
 * Thread-safety: all mutations are protected by a [java.util.concurrent.locks.ReadWriteLock];
 * reads are concurrent.
 */
@Singleton
class SkillRegistry @Inject constructor(
    private val policyEngine: PolicyEngine,
    private val auditDao: AuditDao,
    private val redactor: Redactor,
    private val ioDispatcher: CoroutineDispatcher
) {

    private val lock = java.util.concurrent.locks.ReentrantReadWriteLock()
    private val entries = mutableMapOf<String, RegistryEntry>()

    /**
     * Register a skill from its raw JSON manifest.
     *
     * Flow:
     * 1. Parse and validate the manifest (including signature check).
     * 2. Confirm granted permissions are a subset of what the skill declared.
     * 3. Record an audit event.
     * 4. Store the [RegistryEntry] (replacing any prior version).
     *
     * @param manifestJson Untrusted JSON payload of the skill manifest.
     * @param userGrantedPermissions The permissions the user has explicitly approved.
     *        Must be a subset of [SkillManifest.requestedPermissions]; excess grants are dropped.
     */
    suspend fun register(
        manifestJson: String,
        userGrantedPermissions: Set<SkillPermission>
    ): RegistrationResult = withContext(ioDispatcher) {
        // 1. Parse & validate (includes signature check)
        val parseResult = SkillManifest.parse(manifestJson)
        if (parseResult is SkillManifest.ParseResult.Failure) {
            audit("SKILL_REGISTER_REJECTED", RiskLevel.HIGH,
                "Manifest parse/validation failed: ${parseResult.reason}")
            return@withContext RegistrationResult.Rejected(parseResult.reason)
        }
        val manifest = (parseResult as SkillManifest.ParseResult.Success).manifest

        // 2. Intersect: only grant permissions the skill declared AND the user approved
        val effectivePermissions = userGrantedPermissions intersect manifest.requestedPermissions

        // 3. Record lifecycle event
        val existing = readEntry(manifest.skillId)
        val previousVersion = existing?.manifest?.version

        val entry = RegistryEntry(
            manifest = manifest,
            grantedPermissions = effectivePermissions,
            state = SkillState.ACTIVE
        )
        writeEntry(manifest.skillId, entry)

        val eventSummary = if (previousVersion != null) {
            "Skill '${manifest.skillId}' updated from $previousVersion to ${manifest.version}"
        } else {
            "Skill '${manifest.skillId}' v${manifest.version} registered by '${manifest.author}'"
        }
        audit("SKILL_REGISTERED", RiskLevel.LOW, eventSummary)

        if (previousVersion != null) {
            RegistrationResult.Updated(manifest.skillId, previousVersion)
        } else {
            RegistrationResult.Registered(manifest.skillId)
        }
    }

    /**
     * Activate a currently inactive/revoked skill.
     */
    suspend fun activate(skillId: String): Boolean = withContext(ioDispatcher) {
        val entry = readEntry(skillId) ?: return@withContext false
        if (entry.state == SkillState.ACTIVE) return@withContext true
        writeEntry(skillId, entry.copy(state = SkillState.ACTIVE))
        audit("SKILL_ACTIVATED", RiskLevel.LOW, "Skill '$skillId' activated")
        true
    }

    /**
     * Revoke a skill, preventing any further sandbox creation for it.
     */
    suspend fun revoke(skillId: String): Boolean = withContext(ioDispatcher) {
        val entry = readEntry(skillId) ?: return@withContext false
        writeEntry(skillId, entry.copy(state = SkillState.REVOKED))
        audit("SKILL_REVOKED", RiskLevel.LOW, "Skill '$skillId' revoked")
        true
    }

    /**
     * Returns true if [skillId] is registered and [SkillState.ACTIVE].
     */
    fun isActive(skillId: String): Boolean {
        return readEntry(skillId)?.state == SkillState.ACTIVE
    }

    /**
     * Returns true if [skillId] holds the specified [permission] in its granted set
     * and is currently active.
     */
    fun hasPermission(skillId: String, permission: SkillPermission): Boolean {
        val entry = readEntry(skillId) ?: return false
        return entry.state == SkillState.ACTIVE && permission in entry.grantedPermissions
    }

    /**
     * Returns the granted permissions for a skill, or empty set if unknown/revoked.
     */
    fun grantedPermissions(skillId: String): Set<SkillPermission> {
        val entry = readEntry(skillId) ?: return emptySet()
        return if (entry.state == SkillState.ACTIVE) entry.grantedPermissions else emptySet()
    }

    /**
     * Returns all currently active [RegistryEntry] records.
     */
    fun activeSkills(): List<RegistryEntry> {
        lock.readLock().lock()
        return try {
            entries.values.filter { it.state == SkillState.ACTIVE }.toList()
        } finally {
            lock.readLock().unlock()
        }
    }

    /**
     * Creates a [SkillSandbox] for the given skill, enforcing that the skill is active.
     *
     * @return A fresh [SkillSandbox] bound to the skill's granted permissions, or null
     *         if the skill is unknown or revoked.
     */
    fun createSandbox(
        skillId: String,
        policyEngineOverride: PolicyEngine = policyEngine,
        auditDaoOverride: AuditDao = auditDao
    ): SkillSandbox? {
        val entry = readEntry(skillId) ?: return null
        if (entry.state != SkillState.ACTIVE) return null
        return SkillSandbox(
            manifest = entry.manifest,
            grantedPermissions = entry.grantedPermissions,
            policyEngine = policyEngineOverride,
            auditDao = auditDaoOverride,
            redactor = redactor,
            ioDispatcher = ioDispatcher
        )
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private fun readEntry(skillId: String): RegistryEntry? {
        lock.readLock().lock()
        return try { entries[skillId] } finally { lock.readLock().unlock() }
    }

    private fun writeEntry(skillId: String, entry: RegistryEntry) {
        lock.writeLock().lock()
        try { entries[skillId] = entry } finally { lock.writeLock().unlock() }
    }

    private suspend fun audit(eventType: String, risk: RiskLevel, summary: String) {
        auditDao.insert(
            AuditEventEntity(
                eventType = eventType,
                actor = "SKILL_REGISTRY",
                targetType = "SKILL_REGISTRY",
                targetId = "registry",
                summary = summary,
                riskLevel = risk
            )
        )
    }
}
