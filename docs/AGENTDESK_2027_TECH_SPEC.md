# AgentDesk 2027 — Technical Architecture & Runtime Specification

- **Package:** `com.agentdesk.app`
- **Baseline:** `main @ d47b30c0` (`v3.0.0-rc2` + Phase 0.0 hardening, Kotlin `2.0.0`, AGP `8.5.2`, Gradle `9.1.0`, `compileSdk = 36`, `targetSdk = 35`, `minSdk = 29`)
- **Database:** Room `2.6.1` + SQLCipher `4.6.1` (`AgentDeskDatabase` `v15`, 29 entities, 16 KB ELF aligned)

---

## 1. Module Layering & Strict Dependency Rules

AgentDesk enforces unidirectional dependency flow across its 12 active Gradle modules:

```text
:app
 ├── :feature:chat, :feature:library, :feature:settings
 │     └── :agent, :knowledge, :tools
 │           └── :core:common, :core:device, :core:persistence, :core:security, :core:settings
```

- `:core:*` modules MUST never depend on `:feature:*`, `:agent`, `:tools`, or `:app`.
- All Compose UI collectors across `:feature:*` and `:app` MUST use `collectAsStateWithLifecycle()`.
- `android:largeHeap="false"` and `android:allowBackup="false"` MUST remain set on `<application>` in `app/src/main/AndroidManifest.xml`.

---

## 2. Four-Layer Software-First Execution Pipeline

1. **Layer 1 — User Entry (`:app`, `:feature:chat`):**
   - `AssistantOverlayActivity` (translucent assist overlay), `ChatScreen`, `ShareReceiverActivity`, and `ACTION_PROCESS_TEXT` receiver.
2. **Layer 2 — Deterministic Kotlin Core (`:agent`, `:tools`, `:knowledge`):**
   - `ActionIntentDetector` + `CommandGateway` handle single-step OS intents (alarms, timers, calendar, app launch), `FastPathMessageRouter` (`RemoteInput` + WhatsApp/SMS deep links), `HybridRetriever` (FTS5 + `INT8` quantized vectors), `MlKitDocumentScanProcessor` (OCR), and Scam Text Guard heuristics in `< 50 ms` with zero LLM invocation.
3. **Layer 3 — Dual `LocalInferenceEngine` (`:agent`):**
   - Unified Coroutine/Flow abstraction supporting `LiteRT-LM` (`litertlm-android` 0.17.0+, FunctionGemma 270M default Tier A dispatcher), `MediaPipeLlmRuntime` (`tasks-genai:0.10.35`), and optional `llama.cpp` GGUF backend:
   ```kotlin
   interface LocalInferenceEngine {
       val backendId: String
       suspend fun isReady(): Boolean
       suspend fun warmUp(modelPath: String, config: InferenceConfig): Result<Unit>
       fun generateStructured(
           systemPrefix: String,
           userPrompt: String,
           grammarSchema: String?,
           maxTokens: Int = 256,
           temperature: Float = 0.05f
       ): Flow<String>
       suspend fun release()
   }
   ```
   - **Memory Discipline:** Map weights read-only via `mmap`, enforce `RamCapabilityProfile.maxModelSizeMb` on import, keep static prompt prefixes warm in KV cache (`Q4_0`/`Q8_0`), cap active tool menus to **3–8 domain-filtered tools per turn**, and release via `ResourceGovernor` on idle timeout (`30s / 60s / 120s / 180s`) and `onTrimMemory()`.
4. **Layer 4 — Zero-Cloud Security & Persistence Enclave (`:core:security`, `:core:persistence`):**
   - Every tool execution calls `PolicyEngine.evaluate()` (persisting to `PolicyDecisionDao`), verifies human approval (`DirectMessagePolicyGate` / fail-closed TOCTOU confirmation consumption), writes serialized signed receipts via `AuditChainLock.mutex` + `AndroidKeyStoreAuditReceiptSigner`, and stores data in SQLCipher-encrypted Room.

---

## 3. Hardware Capability Probe & Isolated 16-Token GPU Canary

To prevent mobile Vulkan driver freezes (documented on PowerVR C-series / Tensor G6 and Mali-G715 GPUs), first-launch onboarding runs a one-time `HardwareCapabilityProbe`:

1. Measures usable RAM (`/proc/meminfo`), storage sequential read speed, and CPU ISA (`NEON`/`i8mm`).
2. Checks a static GPU allowlist/denylist (`GLES20.GL_RENDERER` / Vulkan device properties).
3. For candidate GPUs, spawns an isolated probe call running a deterministic **16-token sanity generation** with a strict watchdog timeout (`5 s`) and expected output checksum.
4. On timeout, crash, or checksum mismatch, permanently marks GPU offload disabled for that driver version and falls back cleanly to CPU (`NEON`/`i8mm`) or LiteRT-LM CPU backend.
5. Maps the device silently to **Fast Mode (`4 GB`)**, **Standard Mode (`6 GB`)**, **Enhanced Mode (`8 GB`)**, or **Max Mode (`12+ GB`)**.

---

## 4. Indirect Prompt-Injection & Sensitive-Data Defense

- **Untrusted Context Isolation:** All text originating from notifications, shared PDFs, OCR screenshots, or clipboard inputs MUST be wrapped in `<untrusted_screen_context>...</untrusted_screen_context>` with an explicit passive-data system directive before entering any prompt.
- **Same-Turn Side-Effect Lock:** When a turn reads untrusted external text, autonomous execution of side-effecting tools is blocked unless the user explicitly confirms via a Confirm-Before-Side-Effect modal.
- **Redaction & Blocklists:** `Redactor` strips private PEM keys (pre-chunk), emails, tokens (`ghp_`, `gho_`, `ghu_`, `ghs_`, `ghr_`, `ASIA`, `eyJ`), and OTP patterns before storage or inference. Banking, UPI, authenticator, and password-manager packages are hard-excluded from notification capture and automation.
- **Fail-Closed Cryptography:** `KeyStoreManager`, `DefaultDatabasePassphraseProvider`, and `DefaultAuditKeyProvider` MUST throw `SecurityException` whenever `Security.getProvider("AndroidKeyStore") != null` fails. `AppLockManager` initializes in `AppLockState.LOADING`, enforces `isLockedOut()`, derives PIN keys with `600_000` PBKDF2 iterations, and wipes `CharArray`/`ByteArray` buffers in `finally` blocks.

---

## 5. Android 18 (API 38) & Feb 1, 2027 Native Binary Compliance

1. **16 KB Page Size & `GNU_RELRO`:** Every `.so` inside `arm64-v8a` and `x86_64` APKs MUST satisfy `PT_LOAD p_align >= 0x4000` AND valid `PT_GNU_RELRO` alignment verified by `scripts/verify_16kb_elf.py` and `zipalign -c -P 16 -v 4`. Native code MUST use `sysconf(_SC_PAGESIZE)` instead of hardcoded `4096`.
2. **Process-Isolated `NotificationListenerService` (Phase 2):** To survive Android 18 soft background memory limits without evicting main app pages, `AgentDeskNotificationListenerService` will run in `android:process=":notif_listener"` with zero ML/OCR initialization and a lightweight Binder/Messenger IPC bridge to `NotificationReplyRegistry` in the main process.
3. **ART Sealed-Class & Lock-Free `MessageQueue` Safety:** Prefer hand-written Kotlin fakes over Mockito mocks of sealed classes in instrumented tests; avoid `MessageQueue` reflection.

---

## 6. Hybrid Zero-`INTERNET` Distribution Architecture

- **Google Play Store Track:** Core compressed AAB `< 120 MB` (`0` `INTERNET` permission). Optional Tier A (`~250–300 MB` FunctionGemma 270M) and Tier B/C packs delivered via **Play Asset Delivery** (up to `1.5 GB/pack`, `4 GB` total).
- **GitHub Releases / F-Droid Track:** Slim signed `arm64-v8a` APK (`0` `INTERNET`) + resumable SHA-256-verified Storage Access Framework (SAF) local model import.
- **Signing:** Release `.jks` keystore MUST remain air-gapped outside `C:\AgentDesk` and passed via `AGENTDESK_KEYSTORE_PATH` / environment variables only.
