# Architecture — AgentDesk

## Overview

AgentDesk uses a **strict layered, modular architecture** with a one-way dependency graph.
Each layer may only depend on layers below it. No circular dependencies are permitted.

```
┌─────────────────────────────────┐
│          :app                   │  Shell, navigation, theme
├─────────────────────────────────┤
│   :feature:*  (5 modules)       │  Compose screens + ViewModels
├────────────┬────────────────────┤
│  :agent    │  :tools            │  Command pipeline │ Tool dispatch
│  :knowledge│                    │  Document indexing│
├────────────┴────────────────────┤
│         :core:*  (5 modules)    │  Shared infrastructure
└─────────────────────────────────┘
```

## Module Dependency Graph

| Module | Depends On |
|--------|-----------|
| `:core:common` | — |
| `:core:persistence` | `:core:common` |
| `:core:settings` | `:core:common`, `:core:persistence` |
| `:core:device` | `:core:common`, `:core:persistence` |
| `:core:security` | `:core:common`, `:core:persistence` |
| `:agent` | `:core:common`, `:core:persistence`, `:core:settings` |
| `:tools` | `:core:common`, `:core:persistence`, `:core:settings` |
| `:knowledge` | `:core:common`, `:core:persistence`, `:core:device` |
| `:feature:onboarding` | `:core:common`, `:core:persistence`, `:core:settings`, `:core:device` |
| `:feature:chat` | `:core:common`, `:core:persistence`, `:agent`, `:tools` |
| `:feature:library` | `:core:common`, `:core:persistence`, `:knowledge` |
| `:feature:health` | `:core:common`, `:core:persistence`, `:core:device` |
| `:feature:settings` | `:core:common`, `:core:settings`, `:core:security`, `:core:persistence` |
| `:app` | all of the above |

## Command Pipeline

```
User Input (ChatScreen)
     │
     ▼
CommandGateway.process()
     │
     ├─▶ RuleEngine.evaluate()
     │        └─ Regex + keyword matching
     │           Returns RuleResult(intentName, entities, confidence)
     │
     ├─▶ PolicyEngine.evaluate()           ← ALWAYS called, ALWAYS wins
     │        ├─ Forbidden intent? → Rejected
     │        ├─ HIGH risk? → NeedsConfirmation
     │        ├─ MEDIUM risk? → NeedsConfirmation (opens system UI)
     │        └─ LOW risk? → Accepted
     │        └─ Writes to AuditLog (always)
     │
     └─▶ CommandDao.insert()               ← Every command persisted
              └─ Returns CommandResult to ChatViewModel
```

## Tool Dispatch

```
CommandResult.Accepted / NeedsConfirmation (confirmed)
     │
     ▼
ToolExecutor.execute(ToolRequest)
     │
     ├─ Maps toolId → Android Intent
     │     AlarmClock, ACTION_SENDTO, ACTION_DIAL, ACTION_INSERT,
     │     ACTION_VIEW, getLaunchIntentForPackage, geo:
     │
     ├─ Writes audit entry
     └─ Returns ToolResult (Success | Error | Cancelled)
```

## Key Design Decisions

### 1. PolicyEngine is deterministic, not AI
The PolicyEngine uses a hardcoded `Set<String>` of forbidden intents and risk mappings. No LLM is involved. This guarantees predictable, auditable behavior.

### 2. RuleEngine is regex-only (MVP)
Intent classification uses precompiled `Regex` patterns with confidence scores. No embedding models or cloud NLP in MVP.

### 3. All sensitive actions open system UI
No tool executes silently. Communication tools (SMS draft, dialer) open Android system UI. The user must manually tap Send/Call.

### 4. FTS4 for local search
`TextChunkFtsEntity` uses Room FTS4 (`@Fts4(contentEntity = TextChunkEntity::class)`) for fast private full-text search on indexed documents.

### 5. No cloud backup
`data_extraction_rules.xml` and `backup_rules.xml` exclude all domains. Cloud sync is architecturally disabled and has no UI toggle in MVP.

### 6. Hilt + WorkManager
`AgentDeskApplication` implements `Configuration.Provider` and injects `HiltWorkerFactory`. The default `WorkManagerInitializer` is removed via `tools:node="remove"` in the manifest.

### 7. Audit Key Derivation & Signing Architecture (S-01 & S-06)

AgentDesk maintains a tamper-evident, append-only cryptographic audit trail for every user command, rule evaluation, policy check, tool execution, and background worker task. Each event generates an `AuditEventEntity` that includes a cryptographic receipt (`receiptSignature`) computed using HMAC-SHA256 chained to the previous event's digest (`prevDigest`).

To satisfy both high-security production requirements and reproducible, hermetic testing environments, `DefaultAuditKeyProvider` implements a **three-tier key derivation architecture**:

#### Tier 1 — Production Tier: Hardware-Isolated AndroidKeyStore (StrongBox / TEE)
- **Key Generation & Storage**: HMAC-SHA256 keys (`KeyProperties.KEY_ALGORITHM_HMAC_SHA256`, 256-bit) are generated within the hardware-backed `AndroidKeyStore` provider under alias `"AgentDeskAuditHmacKey"`.
- **Silicon-Level Isolation**: When supported by the host device hardware, keys are backed by a hardware security module: either a Trusted Execution Environment (TEE) or a dedicated StrongBox Keymaster chip.
- **Non-Exportability**: Private key material cannot be extracted or exported from the secure hardware boundary; cryptographic signing operations occur strictly within the hardware crypto engine.
- **Configured Purposes**: Configured exclusively for `KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY`.

#### Tier 2 — Degraded Tier: Persistent Encrypted Fallback in App-Private Storage (S-01)
- **Graceful Degradation**: When `AndroidKeyStore` is unavailable (e.g., in headless JVM test suites, CI runners, or legacy emulator environments without hardware KeyStore services), the key provider seamlessly transitions to a persistent software fallback.
- **Elimination of Ephemeral Key Loss**: Rather than retaining keys only in ephemeral RAM (which would break audit chain verifiability across process restarts), the 256-bit HMAC key is persisted to app-private internal storage at `agentdesk_audit_hmac.enc`.
- **Encryption & Envelope Specification**:
  - The key file is encrypted using authenticated symmetric encryption: **AES-256-GCM** (`AES/GCM/NoPadding`) with a 12-byte IV and 128-bit authentication tag.
  - **Key Encryption Key (KEK) Derivation**: Derived using **PBKDF2WithHmacSHA256** with **10,000 iterations** and a cryptographically secure **16-byte random salt** (`SecureRandom`).
  - **Application-Specific Entropy**: The derivation password combines application identity and private filesystem paths (`packageName` + `filesDir.absolutePath` + `:AgentDeskAuditFallbackHmacEntropyV1`), preventing cross-application key retrieval or decryption.
  - **Binary Payload Format**:
    ```
    [1 byte: Version (0x01)]
    [1 byte: Salt Length (16)] [16 bytes: Salt]
    [1 byte: IV Length (12)]   [12 bytes: GCM IV]
    [N bytes: Ciphertext + 16-byte GCM Auth Tag]
    ```
  - **Atomic File Writes**: Key writes use atomic temp-file creation and rename (`.tmp` -> `.enc`) to avoid partial writes during sudden process death.

#### Tier 3 — Test Tier: In-Memory Fallback & Test Isolation
- **High-Performance In-Memory Cache**: During active execution, the resolved fallback key is cached in an `AtomicReference<SecretKey?>` (`fallbackKeyRef`) for zero-allocation, instant signing access.
- **Hermetic Test Isolation**:
  - Exposes `@VisibleForTesting fun resetFallbackKeyForTesting()` and `clearMemoryCacheForTesting()`.
  - Clears in-memory atomic references and purges all registered fallback key files from disk (including temp directories) between test runs.
  - Guarantees complete isolation between unit tests and prevents state leakage across test cases.

#### Security Policy: Background Execution vs. Administrative Access (S-06)
- **Why Background Agent Tasks Do Not Prompt Biometric Challenges**:
  - The HMAC signing key is intentionally configured with `.setUserAuthenticationRequired(false)`.
  - **Autonomous Background Operation**: AgentDesk acts as an autonomous on-device copilot. Background agents and scheduled workers (such as `RetentionCleanupWorker`, document indexing jobs, habit predictors, and system health monitors) execute silently in the background while the device is locked, charging, or the screen is off.
  - If biometric or device PIN authentication were required for each HMAC signing operation, background workers would immediately throw `UserNotAuthenticatedException` and fail, halting core background maintenance.
  - **Tamper-Evident Write-Only Safety**: Appending an audit log entry (`AuditEventEntity`) is strictly write-only and tamper-evident; it does not read, decrypt, or expose sensitive user data. The append-only hash chain guarantees that retroactive modification or omission of audit entries is cryptographically detectable by any verifier.
- **Administrative Exports & Sensitive Operations Require Active Authenticated Sessions**:
  - In stark contrast to append-only logging, high-privilege administrative actions—such as exporting audit logs to external storage, viewing unredacted audit trails, or executing full database purges (`clearAllUserData`)—strictly require an active authenticated user session token.
  - These actions are guarded by `AppLock` biometric challenges and master encryption keys managed by `KeyStoreManager`.

## Data Flow Diagram

```
User → ChatScreen → ChatViewModel
                         │ CommandGateway
                         │   RuleEngine ──► regex match
                         │   PolicyEngine ─► audit + decision
                         │   CommandDao ──► persist
                         │
                         ▼
                    ToolExecutor
                         │ Android Intent
                         ▼
                    System App (Alarm, SMS, Dialer, Calendar, Maps…)
```
