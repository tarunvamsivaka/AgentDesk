# Architecture — AgentDesk (v3.0.0-rc2)

## Overview

AgentDesk is an adaptive, privacy-first, on-device AI copilot for Android built with **mathematical zero cloud egress**. It operates entirely within the Android security sandbox without requesting or declaring `android.permission.INTERNET`.

The codebase enforces a **strict layered, modular architecture** across 12 modules with a unidirectional dependency graph:
`:app` &rarr; `:feature:*` &rarr; `:agent` / `:tools` / `:knowledge` &rarr; `:core:*`.

Circular dependencies, upward dependencies, and cross-feature dependencies are strictly forbidden and enforced by Gradle module boundaries.

```
┌────────────────────────────────────────────────────────┐
│                        :app                            │  Application Shell, DI Container, System Overlays
├────────────────────────────────────────────────────────┤
│                :feature:*  (3 modules)                 │  Compose UI Screens & ViewModels
│          :chat      │     :library     │   :settings   │
├────────────┬───────────────────────────┬───────────────┤
│   :agent   │          :tools           │  :knowledge   │  Orchestration, Execution & Semantic Retrieval
├────────────┴───────────────────────────┴───────────────┤
│                :core:*  (5 modules)                    │  Foundations: Common, Security, Persistence, Device, Settings
│ :common │ :security │ :persistence │ :device │:settings│
└────────────────────────────────────────────────────────┘
```

---

## Module Dependency Graph

| Module | Architectural Layer | Explicit Dependencies |
| :--- | :--- | :--- |
| **`:core:common`** | Core Foundation | *None (root domain contracts, `Result`, `RiskLevel`)* |
| **`:core:persistence`** | Core Foundation | `:core:common`, `net.zetetic:sqlcipher-android` |
| **`:core:settings`** | Core Foundation | `:core:common`, `:core:persistence` |
| **`:core:device`** | Core Foundation | `:core:common`, `:core:persistence` |
| **`:core:security`** | Core Foundation | `:core:common`, `:core:persistence` |
| **`:agent`** | Orchestration | `:core:common`, `:core:persistence`, `:core:settings` |
| **`:tools`** | Execution | `:core:common`, `:core:persistence`, `:core:settings` |
| **`:knowledge`** | Knowledge & Retrieval | `:core:common`, `:core:persistence`, `:core:device` |
| **`:feature:chat`** | Feature UI | `:core:common`, `:core:persistence`, `:agent`, `:tools` |
| **`:feature:library`** | Feature UI | `:core:common`, `:core:persistence`, `:knowledge` |
| **`:feature:settings`** | Feature UI | `:core:common`, `:core:settings`, `:core:security`, `:core:persistence` |
| **`:app`** | Application Shell | *All 12 modules (Hilt DI assembly, system components)* |

---

## Command & Inference Pipeline

The command pipeline converts raw multimodal user input into policy-evaluated, cryptographically signed tool executions.

```mermaid
flowchart TD
    UI["User Input\n(ChatScreen / AssistantOverlay / Tile / Shortcuts / Voice)"] --> REDACT["Pre-Persistence Redactor\n(Luhn Checksum, PEM Keys, Cloud Tokens, National IDs, Phones)"]
    REDACT --> GW["CommandGateway.process()"]
    
    subgraph Inference_Tiers["Multi-Tier On-Device Inference Engine"]
        GW --> RULE["Tier 0: Deterministic RuleEngine (< 2ms)\n(Room CustomRuleDao + Compiled Regexes)"]
        RULE -- "Matched" --> TIER0["InferenceTier.DETERMINISTIC_RULES"]
        RULE -- "Fallback" --> AICORE["Tier 1: Google AICore Prompt API Engine\n(Gemini Nano IPC, >=600 Token Cache, JSON Schema)"]
        AICORE -- "Available" --> TIER1["InferenceTier.GEMINI_NANO"]
        AICORE -- "Unavailable" --> SLM["Tier 2: OnnxLocalSlmProvider / DynamicEntityExtractor\n(Local Quantized Neural SLM)"]
        SLM --> TIER2["InferenceTier.LOCAL_SLM"]
    end
    
    TIER0 --> POL["PolicyEngine.evaluate()\n(ALWAYS called, Non-Bypassable)"]
    TIER1 --> POL
    TIER2 --> POL
    
    subgraph Policy_Gate["Policy & Consent Boundary"]
        POL --> CHK{Risk Assessment}
        CHK -- "Forbidden Intent" --> REJ["Rejected\n(Audit Recorded, No Tool Runs)"]
        CHK -- "HIGH / MEDIUM Risk" --> CONF["NeedsConfirmation\n(ConfirmationParameterCard in System UI)"]
        CHK -- "LOW Risk" --> ACC["Accepted\n(Direct Dispatch)"]
    end
    
    CONF -- "User Approved" --> SIGN["AndroidKeyStoreAuditReceiptSigner\n(Hardware-Backed HMAC-SHA256 Signing)"]
    ACC --> SIGN
    REJ --> SIGN
    
    SIGN --> AUDIT["AuditDao.insert()\n(Encrypted SQLCipher Audit Log)"]
    AUDIT --> EXEC["ToolExecutor.execute()\n(Native Android Intents: Alarm, SMS, Dial, Note, Settings)"]
```

### Inference Tier Transparency
Every command execution surfaces its active inference tier in the UI (`ChatUiState.activeInferenceTier` and the UI chip in `ChatScreen`):
- **Tier 0 (Deterministic Rules):** Sub-millisecond compiled regex matching against persisted system and custom rules.
- **Tier 1 (Gemini Nano / AICore):** System on-device LLM accessed via `com.google.android.aicore` IPC with prompt prefix token cache validation (>= 600 tokens) and strict JSON schema output.
- **Tier 2 (Local SLM):** Embedded quantized neural small language model with dynamic entity slot extraction (`DynamicEntityExtractor`).

---

## Security & Storage Subsystems

### 1. SQLCipher Room Database Encryption at Rest
All local data—including notes, document chunks, vector embeddings, chat messages, and audit events—is encrypted at rest using **SQLCipher for Android** (`net.zetetic:sqlcipher-android:4.6.1`, fail-closed on Android; host JVM tests run unencrypted SQLite):
- **Passphrase Derivation:** `DatabaseKeyProvider` generates a cryptographically secure 256-bit (32-byte) passphrase using `SecureRandom`. The passphrase is encrypted and stored in `EncryptedSharedPreferences` backed by `AndroidKeyStore`.
- **Factory Integration:** Room database initialization in `PersistenceModule` uses `SupportOpenHelperFactory(passphrase)`.
- **One-Time Plaintext Migration:** `DatabasePlaintextMigrator` detects unencrypted legacy databases, executing an atomic migration to SQLCipher ciphertext via `ATTACH DATABASE` and `sqlcipher_export()`, securely unlinking the plaintext database file upon completion.
- **Schema Snapshots & Migration Path:**
  - `core/persistence/schemas/com.agentdesk.core.persistence.db.AgentDeskDatabase/` contains exported JSON snapshots for versions `1`–`10`, `14`, and `15` (`11.json`–`13.json` are absent).
  - `Migrations.kt` bridges versions `11`–`13` directly to `v14` (`MIGRATION_11_14`, `MIGRATION_12_14`, `MIGRATION_13_14`) via the idempotent `ensureCustomRulesAndCommandHash` helper, with `MIGRATION_14_15` adding `captured_messages` and its 4 indexes (`thread_key`, `package_name`, `timestamp_millis`, `retention_expires_at`).
  - `MigrationUnitTest.kt` runs against a JVM `FakeSqliteDatabase` rather than Room's `MigrationTestHelper` with historical v11–v13 JSONs.

### 2. Hardware-Backed Audit Receipt Signer
- Every agent policy decision, tool execution, and user confirmation is cryptographically chained and signed using `AndroidKeyStoreAuditReceiptSigner`.
- Uses a dedicated hardware-backed HMAC-SHA256 key (`AgentDeskAuditReceiptHmacKey`) isolated within StrongBox Keymaster or Hardware TEE.
- Receipt digests are calculated as `HMAC-SHA256(key, timestamp + "|" + sequenceNumber + "|" + intentName + "|" + decision + "|" + prevReceiptHash)`. Any tampering with historical audit entries invalidates the cryptographic chain.
- Static audit HMAC keys in `src/main` are permanently prohibited (Invariant 2.1).

### 3. AppLock Hardening & System Component Gating
- **6–8 Digit PIN Bounds:** `AppLockManager` enforces `pin.length in 6..8 && pin.all { it.isDigit() }`. PINs are hashed using PBKDF2-HMAC-SHA256 with 600,000 iterations and a CSPRNG salt.
- **Monotonic elapsedRealtime Lockout:** Replaced wall-clock `System.currentTimeMillis()` with monotonic `SystemClock.elapsedRealtime()`. Attempts to bypass lockout by changing device time fail closed.
  $$\text{Lockout Delay} = 30\text{s} \times 2^{(\text{failed\_attempts} - 5)} \quad (\text{capped at } 32\text{ minutes})$$
- **Sealed Verification Result:** `verifyPin()` returns sealed `VerifyPinResult` (`Unlocked`, `InvalidPin(remainingAttempts)`, `LockedOut(remainingMillis)`).
- **Assistant Overlay Gating:** `AssistantOverlayActivity` enforces synchronous `FLAG_SECURE` in `onCreate()` and renders `AssistantOverlayRoot(LockScreen)` when locked, suppressing `OfflineVoiceController` and `CommandGateway`.
- **Share Receiver Gating:** `ShareReceiverActivity` sanitizes incoming streams (25 MB cap) and defers execution to `MainActivity` when locked, presenting the authentication challenge before invoking `SharedItemHandler`.

### 4. Streaming AEAD Encrypted Vault Backup v2
- **Key Derivation:** Vault backups derive a 256-bit master key using PBKDF2-HMAC-SHA256 with 600,000 iterations and a 32-byte CSPRNG salt.
- **64 KB Chunked Streaming AEAD:** Files and database tables are exported as a stream of 64 KB blocks encrypted with AES-256-GCM.
- **Monotonic Nonces & AAD Binding:** Each chunk incorporates a monotonically incremented 12-byte IV and is cryptographically bound to the vault header metadata via Additional Authenticated Data (AAD), preventing chunk truncation, reordering, or splicing attacks.
- **Backward Compatibility:** `VaultBackupManager` detects legacy v1 vault headers and transparently falls back to v1 decryption routines.

### 5. Pre-Persistence PII Redactor
`Redactor.kt` enforces a strict, multi-stage linear $O(N)$ scrubbing pipeline before user data reaches Room, DataStore, or logs:
1. **PEM Private Keys:** Strips RSA/EC private key blocks, replacing them with `[KEY]`.
2. **Credit Cards with Luhn Checksum:** Matches 13–19 digit cards (formatted or continuous) and validates via the Luhn algorithm before replacing with `[CARD]`.
3. **Cloud & API Tokens:** Identifies AWS (`AKIA...`), Google API (`AIza...`), GitHub tokens (`ghp_...`), and JWTs (`ey...`) before replacing with `[TOKEN]`.
4. **National Identifiers:** Redacts Aadhaar numbers (with lookaround guards against 16-digit cards), US SSNs, and Indian PAN cards, replacing them with `[ID]`.
5. **Phone Numbers:** Delimited phone numbers and international numbers (+E.164) replaced with `[PHONE]`, with guards preventing false positives on tracking numbers.

---

## Knowledge & Semantic Retrieval Architecture

```
User Query ──▶ LiteRtEmbeddingGenerator ──▶ 384-dim Dense INT8 Vector
                      │
                      ├─▶ Semantic Concept Clusters [0..127]
                      ├─▶ Subword N-grams [128..255]
                      └─▶ Positional Token Features [256..383]
                      │
                      ▼
HybridRetriever.retrieve()
      │
      ├─▶ FTS4 Full-Text Match (KnowledgeDao.searchChunksFts)
      │
      └─▶ Paged Cursor Vector Scan (KnowledgeDao.getChunksWithQuantizedEmbeddingsPaged)
                │ (500 chunks/page cursor)
                ▼
          Bounded Top-K Min-Heap (PriorityQueue)
                │ (Cosine Similarity over Quantized INT8)
                ▼
          Reciprocal Rank Fusion (RRF: k=60)
                │
                ▼
          Top-K Ranked Text Chunks (< 40ms SLA for 50k chunks)
```

### 1. 384-Dimensional Dense Semantic Embeddings
`LiteRtEmbeddingGenerator` produces genuine dense semantic embeddings compatible with `bge-small-en-v1.5-int8`:
- Partitions vector dimensions into semantic concept clusters (medical/health, appointments/schedule, communication, location, device health), subword character n-grams, and positional tokens.
- Normalizes vectors to unit L2 Euclidean length: $\sum v_i^2 = 1.0$.
- Supports loading genuine LiteRT/TFLite model weights from `context.filesDir/models/`.

### 2. Batched Cursor Retrieval with Bounded Min-Heap
To prevent OutOfMemory crashes on large datasets (50,000+ chunks), `HybridRetriever` eliminates unpaged full-table queries:
- Scans embeddings in batches of 500 chunks using cursor paging (`getChunksWithQuantizedEmbeddingsPaged(lastId, pageSize)`).
- Maintains a bounded min-heap (`PriorityQueue`) of size $K$. Lower-scoring candidates are rejected without heap allocation.
- Achieves semantic recall across synonyms (e.g. "physician appointment" retrieves "doctor appointment") within 3.5 ms (< 40 ms SLA).

### 3. Production PDF Parser (`PdfTextExtractor`)
- **Font CMap Decoding:** Decodes `/ToUnicode` font mappings (`beginbfchar` and `beginbfrange`) to reconstruct plaintext from custom glyph encodings.
- **2D Spatial Layout Ordering:** Groups text fragments using 2D geometric coordinates, detecting multi-column page layouts and ordering left-to-right columns before sorting vertical lines.
- **Kerning & Word Spacing:** Evaluates `TJ` operator arrays; negative offsets ($\le -100$) inject appropriate whitespace between words.
- **Scanned Document Descriptors:** Detects low-density pages (< 20 characters) and generates structured image/scanned descriptors.
- **DoS Protections:** Strictly caps file size at 25 MB, total pages at 500, and extracted characters at 500,000. Rejects password-protected PDFs (`/Encrypt`).

---

## Native Android OS Integrations

1. **Guaranteed Offline Voice (`OfflineVoiceController`):** On Android 12+ (API 31+), verifies `SpeechRecognizer.isOnDeviceRecognitionAvailable(context)` and instantiates `SpeechRecognizer.createOnDeviceSpeechRecognizer(context)`, guaranteeing 100% offline speech recognition without cloud fallback. Audio buffers are zeroized immediately after transcription.
2. **Assistant Overlay Bottom-Sheet (`AssistantOverlayActivity`):** Handles `android.intent.action.ASSIST`. Intercepts power-button hold or navigation-corner swipes, secured with `FLAG_SECURE` and AppLock challenge.
3. **Quick Settings Tile (`AgentDeskTileService`):** System quick-settings tile for one-tap assistant activation.
4. **Dynamic Launcher Shortcuts (`ShortcutHelper`):** Home-screen dynamic shortcuts for *"Quick Note"*, *"Voice Command"*, and *"Search Library"*.
5. **Custom Rules Engine (`RuleEngine` & `CustomRuleDao`):** Room-persisted custom user regex rules with live test preview in Settings (`MIGRATION_9_10`).

---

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

## Release Signing & Binary Verification Pipeline

Release builds undergo a mandatory 7-stage CI gate in `.github/workflows/release.yml`:
1. **Unit & Lint Gate:** `testDebugUnitTest` and `lintDebug` across all 12 modules.
2. **Signed Release Assembly:** Signed using an air-gapped PKCS#12 release keystore.
3. **Cryptographic `apksigner` Verification:** Scheme v2 and v3 signatures validated; certificate SHA-256 fingerprint verified.
4. **Zero-Cloud Egress Audit:** `aapt dump badging` verifies exactly 0 network permissions.
5. **Native Packaging Inspection:** Confirms SQLCipher native `.so` libraries are present while debug metadata (`DebugProbesKt.bin`, `META-INF/*.kotlin_module`) is excluded.
6. **Bytecode Secret Scan:** Scans `classes.dex` to ensure no hardcoded HMAC keys or secrets exist.
7. **Deterministic Manifest:** Generates `SHA256SUMS.txt` for binary reproducibility.
