package com.agentdesk.agent.skill

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.KeyPair
import java.security.MessageDigest

/**
 * Capability permissions that a third-party skill may request.
 *
 * These are the ONLY permissions that can ever be granted to a skill.
 * Third-party skills never receive raw data — they receive filtered summaries
 * and must propose all external actions through [SkillSandbox].
 */
enum class SkillPermission {
    /** May receive anonymized/redacted document summaries */
    READ_DOCUMENTS,
    /** May propose (but never execute) actions for user confirmation */
    PROPOSE_ACTIONS,
    /** May trigger informational alerts visible to the user */
    TRIGGER_ALERTS,
    /** May receive health and device-state summaries (no raw sensor data) */
    ACCESS_HEALTH
}

/**
 * Parsed data model for a signed skill package manifest.
 *
 * A skill manifest declares the skill's identity, its author, and the
 * set of permissions it requires. The [signatureSha256] must match
 * SHA-256(canonical JSON of remaining fields) for the manifest to be
 * considered authentic. When provided, [publicKeyEd25519] and [signatureEd25519]
 * provide asymmetric digital signature verification over the canonical manifest JSON.
 *
 * Manifests are immutable once parsed. All fields are validated on
 * construction via [SkillManifest.parse].
 */
@Serializable
data class SkillManifest(
    /** Globally unique skill identifier. Lowercase dot-separated reverse domain: "com.example.skillname". */
    val skillId: String,
    /** SemVer string: "1.2.3" */
    val version: String,
    /** Human-readable display name. Max 64 chars. */
    val displayName: String,
    /** Human-readable description. Max 512 chars. */
    val description: String,
    /** Author name or organisation. Max 128 chars. */
    val author: String,
    /**
     * Lowercase hex SHA-256 of the canonical JSON of the manifest fields
     * (excluding signature fields), sorted by key, with no extra whitespace.
     * See [SkillManifest.computeExpectedSignature] for exact algorithm.
     */
    val signatureSha256: String,
    /** Set of permissions the skill declares it needs. Must be a subset of [SkillPermission]. */
    val requestedPermissions: Set<SkillPermission>,
    /** Optional Ed25519 public key (hex or base64) for asymmetric digital signature verification. */
    val publicKeyEd25519: String? = null,
    /** Optional Ed25519 digital signature (hex or base64) over the canonical manifest JSON. */
    val signatureEd25519: String? = null
) {

    companion object {
        private val SKILL_ID_REGEX = Regex("""^[a-z][a-z0-9]*(\.[a-z][a-z0-9]*){1,10}$""")
        private val SEMVER_REGEX   = Regex("""^\d+\.\d+\.\d+$""")

        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Creates a signed [SkillManifest] with a valid [signatureSha256], and optional Ed25519 signature fields.
         */
        fun createSigned(
            skillId: String,
            version: String,
            displayName: String,
            description: String,
            author: String,
            requestedPermissions: Set<SkillPermission>,
            publicKeyEd25519: String? = null,
            signatureEd25519: String? = null
        ): SkillManifest {
            val unsigned = SkillManifest(
                skillId = skillId,
                version = version,
                displayName = displayName,
                description = description,
                author = author,
                signatureSha256 = "",
                requestedPermissions = requestedPermissions,
                publicKeyEd25519 = publicKeyEd25519,
                signatureEd25519 = signatureEd25519
            )
            val sig = computeExpectedSignature(unsigned)
            return unsigned.copy(signatureSha256 = sig)
        }

        /**
         * Creates a signed [SkillManifest] with both SHA-256 and an asymmetric Ed25519 digital signature.
         */
        fun createSignedEd25519(
            skillId: String,
            version: String,
            displayName: String,
            description: String,
            author: String,
            requestedPermissions: Set<SkillPermission>,
            keyPair: KeyPair
        ): SkillManifest {
            val pubKeyHex = Ed25519Verifier.encodePublicKeyHex(keyPair.public)
            val unsigned = SkillManifest(
                skillId = skillId,
                version = version,
                displayName = displayName,
                description = description,
                author = author,
                signatureSha256 = "",
                requestedPermissions = requestedPermissions,
                publicKeyEd25519 = pubKeyHex,
                signatureEd25519 = ""
            )
            val canonicalJson = computeCanonicalJson(unsigned)
            val sha256 = computeExpectedSignature(unsigned)
            val ed25519SigHex = Ed25519Verifier.signHex(keyPair.private, canonicalJson.toByteArray(Charsets.UTF_8))
            return unsigned.copy(
                signatureSha256 = sha256,
                signatureEd25519 = ed25519SigHex
            )
        }

        /**
         * Serialize a [SkillManifest] to JSON string.
         */
        fun toJson(manifest: SkillManifest): String {
            return json.encodeToString(serializer(), manifest)
        }

        /**
         * Parse and validate a [SkillManifest] from a JSON string.
         *
         * @param rawJson Untrusted JSON payload.
         * @return [ParseResult.Success] with the parsed manifest, or [ParseResult.Failure] with
         *         a human-readable reason.
         */
        fun parse(rawJson: String): ParseResult {
            if (rawJson.length > 65_536) {
                return ParseResult.Failure("Manifest JSON exceeds 64 KiB size limit")
            }
            val manifest = try {
                json.decodeFromString<SkillManifest>(rawJson)
            } catch (e: Exception) {
                return ParseResult.Failure("Invalid JSON: ${e.message?.take(200)}")
            }
            return manifest.validate()
        }

        /**
         * Computes the canonical JSON representation of manifest fields (excluding signature fields),
         * ordered alphabetically by key with no extra whitespace.
         */
        fun computeCanonicalJson(manifest: SkillManifest): String {
            val permissionsJson = manifest.requestedPermissions
                .map { "\"${it.name}\"" }
                .sorted()
                .joinToString(",", "[", "]")
            val pubKeyPart = if (!manifest.publicKeyEd25519.isNullOrBlank()) {
                ""","publicKeyEd25519":"${manifest.publicKeyEd25519}""""
            } else ""
            return """{"author":"${manifest.author}","description":"${manifest.description}","displayName":"${manifest.displayName}"$pubKeyPart,"requestedPermissions":$permissionsJson,"skillId":"${manifest.skillId}","version":"${manifest.version}"}"""
        }

        /**
         * Computes the expected SHA-256 signature for a manifest, excluding the
         * signature fields. Used by [validate] to check the manifest's integrity.
         *
         * Canonical form: alphabetically-ordered JSON keys, no extra whitespace, UTF-8.
         */
        fun computeExpectedSignature(manifest: SkillManifest): String {
            val canonical = computeCanonicalJson(manifest)
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest(canonical.toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }

    /**
     * Validates this manifest's fields and cryptographic signatures (SHA-256 and Ed25519 if present).
     *
     * @return [ParseResult.Success] if valid, [ParseResult.Failure] otherwise.
     */
    fun validate(): ParseResult {
        if (!SKILL_ID_REGEX.matches(skillId)) {
            return ParseResult.Failure("Invalid skillId '$skillId': must be lowercase dot-separated reverse domain")
        }
        if (!SEMVER_REGEX.matches(version)) {
            return ParseResult.Failure("Invalid version '$version': must be semver e.g. 1.0.0")
        }
        if (displayName.isBlank() || displayName.length > 64) {
            return ParseResult.Failure("displayName must be 1–64 chars")
        }
        if (description.length > 512) {
            return ParseResult.Failure("description must be ≤ 512 chars")
        }
        if (author.isBlank() || author.length > 128) {
            return ParseResult.Failure("author must be 1–128 chars")
        }
        if (!Regex("""^[0-9a-f]{64}$""").matches(signatureSha256)) {
            return ParseResult.Failure("signatureSha256 must be a 64-char lowercase hex SHA-256")
        }
        // Cryptographic SHA-256 signature check
        val expected = computeExpectedSignature(this)
        if (!MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                signatureSha256.toByteArray(Charsets.UTF_8)
            )
        ) {
            return ParseResult.Failure("Manifest signature mismatch: package may be tampered")
        }

        // Ed25519 asymmetric signature check if present
        if (publicKeyEd25519 != null || signatureEd25519 != null) {
            if (publicKeyEd25519.isNullOrBlank()) {
                return ParseResult.Failure("publicKeyEd25519 is missing or empty")
            }
            if (signatureEd25519.isNullOrBlank()) {
                return ParseResult.Failure("signatureEd25519 is missing or empty")
            }
            val ed25519Verified = Ed25519Verifier.verifyManifest(this)
            if (!ed25519Verified) {
                return ParseResult.Failure("Manifest Ed25519 signature mismatch: package may be tampered or invalid signature")
            }
        }

        return ParseResult.Success(this)
    }

    sealed class ParseResult {
        data class Success(val manifest: SkillManifest) : ParseResult()
        data class Failure(val reason: String) : ParseResult()
    }
}
