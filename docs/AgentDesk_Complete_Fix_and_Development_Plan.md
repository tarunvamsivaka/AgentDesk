# AgentDesk QA Report, Fix Plan & Development Roadmap

**Builds tested**

| File | Package | Version | Signing | Size |
| :--- | :--- | :--- | :--- | :--- |
| `app-debug.apk` | `com.agentdesk.app.debug` | `0.1.0-mvp-debug` (versionCode 1) | Android debug certificate (v2) | 64 MB, 26 DEX files, not minified |
| `app-release-unsigned.apk` | `com.agentdesk.app` | `0.1.0-mvp` (versionCode 1) | Unsigned | 6.9 MB, R8-minified |

Build provenance (release): AGP 8.5.2, git revision `7e176fe5d730d8408a4681d3a28ff0549884253e`. minSdk 29, targetSdk 35, compileSdk 36.

---

## 1. Executive Summary

**Verdict: not ready for internal testers, closed beta, or store submission.**

The app has a solid architectural base: it has no internet permission, a Room database with explicit migrations up to version 9, a policy engine, consent records, an audit chain, and a PIN stored as a salted hash. It also has several gaps that matter. The release build contains a hardcoded secret, ships a debug artifact, requests permissions the handover said to remove, has an AppLock bypass through the share receiver, and stores data without encryption while the UI describes it as secure. Several AI and search claims in the UI are not backed by the code that is actually in the build.

**The release gate script works, and it fails the release build.** Run against `app-release-unsigned.apk`, three of its four automated checks fail, and the fourth (signature) fails because the APK is unsigned:

| Gate step | Result | Evidence |
| :--- | :--- | :--- |
| [3/6] APK signature | FAIL | No v1, v2, or v3 signature in the release APK |
| [4/6] Forbidden permissions | FAIL | `ACCESS_NETWORK_STATE`, `USE_FINGERPRINT`, `PACKAGE_USAGE_STATS` present |
| [5/6] `DebugProbesKt.bin` leak | FAIL | `DebugProbesKt.bin` present at APK root |
| [6/6] Hardcoded audit HMAC key | FAIL | `AGENTDESK_AUDIT_CHAIN_HMAC_KEY` string found in `classes.dex` |
| [1/6], [2/6] Lint, unit tests, build | Not run | No source code or Gradle project was provided |

Those four failures match the handover's Phase 1 tickets (QA-01, QA-05, QA-11, QA-15), so the handover's Phase 1 work has not been implemented in this build. The Phase 1 plan is still the right starting point.

---

## 2. Scope, Method & Limitations

**What I did**

- Decoded both manifests (permissions, exported components, intent filters, SDK levels, backup and debuggable flags).
- Mapped the package structure and obfuscated class layout of both DEX sets.
- Scanned DEX strings and bytecode call sites for cryptography, key handling, logging, window flags, KDF parameters, and storage.
- Read user-facing copy (strings) for accuracy against the implementation.
- Ran the handover's release gate checks against the release APK.

**What I could not do**

- **No runtime testing.** There is no Android device, emulator, or KVM in this environment. Every behavioral finding below is inferred from code and strings and must be confirmed on a device. Section 8 is a checklist for that.
- **No source code.** Lint, unit tests, and Gradle builds could not be checked. Obfuscated names (`B2/g`, `F2/e`) were traced by bytecode, so some attributions are marked as "appears to be".
- **Store and policy claims** (Play review outcomes, F-Droid acceptance) are judgments based on the published policies, not confirmed reviews.

---

## 3. What Works Well (Keep These)

1. **No `INTERNET` permission in either build.** The app cannot reach the network at the OS level, so the "No data leaves your device" claim is enforced, not just promised. No `http(s)://` endpoints appear in the release strings.
2. **`allowBackup="false"`** in the release manifest, which keeps app data out of standard `adb backup` and cloud backup.
3. **R8 minification** on release, with obfuscated internals.
4. **Clean exported-component surface.** The release has three exported activities and one exported tile service. The tile service requires `BIND_QUICK_SETTINGS_TILE`, and the widget receiver is scoped to `APPWIDGET_UPDATE`.
5. **Explicit database migrations.** Room migrations `1→2` through `8→9` exist, and the app's own code does not call `fallbackToDestructiveMigration`. Destructive fallback appears only in Room's library messages.
6. **PIN stored as a salted hash** (`pin_hash_b64` and `pin_salt_b64`), not as plaintext.
7. **Overlay sets `FLAG_SECURE`** (value 8192) while it is displayed, which blocks screenshots and screen recording of the assistant overlay.
8. **Encrypted export uses AES-256-GCM** with a 128-bit tag and a 12-byte IV, which is the correct construction.
9. **Audit chain with digests.** The `audit_event` table includes `prev_digest`, `receipt_digest`, `chain_id`, and `sequence_number`, so the design supports tamper detection.
10. **Honest deletion copy.** The reset dialog states that deletion "cannot be undone" and says which files are not removed.
11. **Consent records and a policy engine** are present, which fits the local-first, user-controlled design.

---

## 4. Findings

Severity scale: **Critical** = must fix before any tester receives a build; **High** = must fix before beta; **Medium** = fix before store launch; **Low** = backlog.

### 4.1 Critical

**C-1. Hardcoded audit HMAC secret ships in the release build.**
- Evidence: the string `AGENTDESK_AUDIT_CHAIN_HMAC_KEY_V1_2026_SECURE` is in the static initializer of an obfuscated class (`B2/g`). That class is constructed from `PolicyEngine` and `ChatViewModel` in the release build.
- Impact: anyone who unzips the APK can read the key and forge audit receipts. Obfuscation does not hide string constants. The audit trail is the app's main evidence of what the agent did, so this undermines it.
- Note: a second literal, `AgentDeskAuditReceiptHmacV1`, appears in the keystore-backed signer class. It may be a label, not a key. It must be confirmed and removed if it is a key.
- Fix: handover QA-05. Remove the secret from `src/main` entirely, route all signing through the Android Keystore, and fail closed if the Keystore is unavailable. The release gate already checks for this string, so it will catch a regression.

**C-2. The release gate fails: debug artifact and forbidden permissions in the release APK.**
- `DebugProbesKt.bin` is at the APK root. It is a kotlinx-coroutines debug artifact and should never ship.
- `ACCESS_NETWORK_STATE`, `USE_FINGERPRINT`, and `PACKAGE_USAGE_STATS` are in the merged manifest.
- Fix: handover QA-01 (packaging excludes), QA-11 (`tools:node="remove"`), and QA-15. Re-run the gate.

**C-3. AppLock is bypassed through the share receiver.**
- Evidence: `ShareReceiverActivity` is exported with four `SEND` filters (`text/plain`, `image/*`, `application/pdf`, `*/*`). No reference to `AppLockManager` or any lock state was found in its code or its helper classes (`share/a`, `share/a$a`).
- Impact: while the app is locked, anyone can share content into AgentDesk, and that content is ingested. Shared content can be indexed and searched, so this also bypasses the lock's purpose.
- Fix: handover QA-03. Inject `AppLockManager`, block ingestion until unlocked, and add an instrumentation test that shares a file while locked and asserts nothing is stored.

### 4.2 High

**H-1. Weak PIN policy and no lockout.**
- Evidence: the PIN dialog says "Choose a PIN between 4 and 8 digits." No `failed_attempts` or lockout strings exist in the build.
- The PIN is hashed with PBKDF2 at 10,000 iterations, in the class that appears to hold app-lock state. That is far below current guidance for a low-entropy secret.
- Impact: a 4-digit PIN with no attempt limit can be brute-forced quickly by anyone who can read the app's data (for example, on a rooted device or from a forensic image).
- Fix: handover QA-04, with two additions. Raise the PIN minimum to 6 digits, and move the PIN hash to 600,000 PBKDF2 iterations or a memory-hard KDF. Store the lockout deadline together with the boot ID, because `elapsedRealtime()` resets on reboot.

**H-2. The vault is weaker than the plan requires, and loads entire files into memory.**
- Evidence: the export copy says "PBKDF2 (100k rounds)", and the code uses 100,000 iterations. The size limit is 52,428,800 bytes (50 MB), which suggests the whole vault is buffered in memory.
- Impact: 100,000 iterations is below the 600,000 the plan requires. Buffering up to 50 MB risks out-of-memory crashes on mid-range devices.
- Fix: handover QA-10 (600k iterations, 64 KB chunked streaming, v1 import preserved). Require approval under Section 1.3 before changing KDF parameters.

**H-3. The database is not encrypted, but the UI calls it secure.**
- Evidence: there is no SQLCipher library in the APK, and no `libsqlcipher.so` among the native libraries. The UI says "Create, append to, and search secure local notes." The database contains notes, documents, conversations, consent records, audit events, and device health snapshots.
- Impact: on a rooted or compromised device, or from a forensic image, all of that content is readable without the PIN. The word "secure" overstates the protection.
- Fix: handover QA-02 (SQLCipher with a Keystore-wrapped key). Until it ships, change the copy from "secure" to something accurate, such as "stored in app-private storage on this device".

**H-4. Permission to `PACKAGE_USAGE_STATS` is requested and used, and Google Play restricts it.**
- Evidence: `UsageStatsManager` is referenced with `queryEvents`, and a `usageStatsProvider` is in the code. The permission is in the manifest.
- Impact: Play Console reviews `PACKAGE_USAGE_STATS` strictly and rejects most apps that cannot show a core need for it. The handover already flagged this as a launch blocker.
- Fix: handover QA-11 and Phase 4 `AmbientTriggerEngine`. Replace usage-based triggers with time, battery, and charging heuristics, and remove the permission.

**H-5. Sensitive permissions without clear product justification.**
- Requested in the release manifest: `READ_CONTACTS`, `READ_CALENDAR`, `WRITE_CALENDAR`, `READ_MEDIA_AUDIO`, `RECORD_AUDIO`, `SET_ALARM`, `USE_BIOMETRIC`, `USE_FINGERPRINT`, `RECEIVE_BOOT_COMPLETED`, `POST_NOTIFICATIONS`.
- Evidence: contacts, calendar, and microphone have matching UI strings. I did not find UI copy or code that clearly uses `READ_MEDIA_AUDIO`, and `USE_FINGERPRINT` is deprecated in favor of `USE_BIOMETRIC`.
- Impact: each unexplained permission raises review risk, reduces user trust, and must appear in the Play Data Safety form.
- Fix: keep only the permissions with a feature behind them. Remove `USE_FINGERPRINT`. Confirm `READ_MEDIA_AUDIO` is needed or remove it. Add a rationale screen before each runtime request.

**H-6. Sunrise and sunset values are fabricated when location is unavailable.**
- Evidence: the app logs "Could not get last known location... Falling back to hardcoded sunrise/sunset values."
- Impact: this violates the handover's "no stubs masquerading as production" rule. A user who sees a sunrise time will assume it was computed for their location.
- Fix: show "Location unavailable, cannot calculate sunrise and sunset" instead. Keep the hardcoded values only in tests.

**H-7. The "semantic" search is a hashed bag-of-words model, not a neural embedding.**
- Evidence: the embedding generator's model version is `feature-hash-384-v1`. The code lowercases text, splits on `[^a-z0-9]+`, and hashes tokens into a 384-dimension vector. No ML runtime or model file is bundled.
- Impact: it can find documents that share words with a query, but it cannot find synonyms or paraphrases. Any copy or documentation that says "semantic", "AI-powered", or "understands meaning" overstates what is there.
- Fix: decide whether the product needs real embeddings. If yes, handover QA-08 (on-device MiniLM or BGE with a tokenizer). If no, rename the feature to "keyword and hashed-vector search" and rewrite the copy. Either way, the release gate should check that the model version string matches what the code does.

**H-8. The on-device AI tiers are labeled as AI, but no AI runtime is bundled.**
- Evidence: the device-tier copy says "All features enabled. On-device AI, rich media, and full indexing," and "Most features enabled. AI suggestions with conservative resource usage." The APK contains only two native libraries (`libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`). There is no LiteRT, MediaPipe, ONNX Runtime, llama.cpp, or AICore library.
- The SLM provider is tagged `onnx_local_slm`, but no ONNX runtime is present to run it.
- Impact: a tester on a capable device may see the tier promise AI that the build cannot run. This violates the handover's honest-tier rule.
- Fix: handover QA-07. Until real inference ships, the UI must show the actual tier (`Tier 0`: no AI) and never a tier that the device cannot run. Verify on device what the chat and suggestion features do when the model is missing.

**H-9. Secret redaction covers only phone numbers in the build I could inspect.**
- Evidence: the only redaction regex visible in the strings is a phone-number pattern. No JWT, PEM, AWS, GCP, GitHub, SSN, PAN, Aadhaar, or Luhn detectors were found.
- Impact: notes and documents that contain API keys or card numbers will be stored and indexed in plain text, and the audit log's `redacted_details` may keep them.
- Fix: handover QA-14, with the boundary checks and test fixtures listed in the plan.

**H-10. Launch copy and tier names are inconsistent with the build.** Summarized from H-3, H-7, and H-8. The app says "secure", "semantic", "on-device AI", and "No data leaves your device" in different places. The last of these is true at the network level. The first three are not yet true. Copy needs a single review pass before any tester sees it.

### 4.3 Medium

**M-1. Reset is not atomic.** The copy says "Deletion did not finish. Some local data may already be removed; retry to finish." A partial wipe leaves the user with a mix of deleted and remaining data, including possibly the PIN and the vault. Make the reset transactional, or write a clear recovery path. Test by killing the process mid-reset.

**M-2. `String.hashCode()` is used in `PolicyEngine.evaluate` and `confirmationPromptFor`.** If these values identify confirmations or policy decisions, a 32-bit hash can collide, and a collision could approve the wrong action. Replace with a SHA-256 digest. Confirm whether this is a security decision in code review.

**M-3. Legacy AES/CBC code is still present.** The `AES/CBC/PKCS7Padding` cipher is in the build. Unauthenticated CBC is outdated. If nothing calls it, remove it (handover QA-15). If something does, migrate it to AES-GCM.

**M-4. `material-icons-extended` is still bundled.** The version file is in the release META-INF. This adds size and build time. Replace with the specific icons used (handover QA-15).

**M-5. `dataExtractionRules` content was not verified.** `allowBackup` is off, but the rules XML was not decoded in this pass. Verify that databases and vault files are excluded from device transfer on Android 12 and later.

**M-6. `AssistantOverlayActivity` is the assistant entry point and is exported with the `ASSIST` action.** That is expected for an assistant role, but its lock gating needs runtime testing (Section 8, test T-3).

**M-7. Logging.** A `Log.i` call in `RetentionCleanupWorker` passes a runtime value. Review all logs in release builds for personal content, and strip verbose logging from release.

### 4.4 Low

- **L-1.** `androidx.compose.ui.tooling` `LoremIpsum` helper strings are in the release DEX. No app code calls it, so it is dead code that R8 kept. Remove the tooling dependency from release and confirm it is only in `debugImplementation`.
- **L-2.** The debug APK is 64 MB because it is not minified and includes Compose material and Material 3 classes. That is expected for debug, but make sure it is never distributed to testers as a release.
- **L-3.** Error copy such as "AgentDesk could not safely complete or record this action. Check the target app before retrying." is vague. Name the failing step and what the user can do.
- **L-4.** The string "Cloud Sync" appears in the build beside Material icon names (`Filled.Upload`). I found no sync feature or network code behind it. Confirm it is not shown in any screen, because it would contradict the zero-egress claim.

### 4.5 Checked and Cleared

- **No network endpoints** in release strings (`http://` and `https://` literals were only from libraries).
- **No `api.anthropic`, `openai`, `gemini`, `firebase`, `crashlytics`, or analytics SDK references** in the release strings.
- **No `Toast` debug messages, `TODO`s, or "John"/"Mom" keyword stubs** in the release strings.
- **No `MD5` or `SHA-1` usage** in the release strings.
- **No `fallbackToDestructiveMigration` call** in app code.
- **No debug-only `DefaultAuditReceiptSigner` class** in release (its key string is still present through `B2/g`, see C-1).
- **Overlay `FLAG_SECURE` and `appLockManager` reference** are present (see section 3, item 7). Full AppLock enforcement is still unverified at runtime.

---

## 5. Fix Plan (Prioritized)

This plan follows the handover's phases and adds the items found in this review. Each item is linked to its finding ID.

### Sprint 0: Release blockers (about 1 week)

| # | Task | Finding | Gate |
| :- | :--- | :--- | :--- |
| 0.1 | Exclude `DebugProbesKt.bin` in `packaging.resources.excludes` | C-2 | None |
| 0.2 | Remove `ACCESS_NETWORK_STATE`, `USE_FINGERPRINT`, `PACKAGE_USAGE_STATS` with `tools:node="remove"`. Use `USE_BIOMETRIC` only. | C-2, H-4, H-5 | Removing permissions needs no approval |
| 0.3 | Move the audit HMAC secret to test-only code. Bind the Keystore signer. Fail closed. | C-1 | Crypto change: approval required |
| 0.4 | Gate `ShareReceiverActivity` on `AppLockManager`. Add instrumentation test. | C-3 | None |
| 0.5 | Replace fabricated sunrise and sunset values with an honest "unavailable" state | H-6 | None |
| 0.6 | Replace "secure" copy for unencrypted storage with accurate copy | H-3, H-10 | None |
| 0.7 | Configure release signing from environment variables. Re-run the gate. | C-2 (signature) | Signing config: approval required |
| 0.8 | Bump to `versionCode 2`, `versionName 1.0.1-rc1`. Record old values in the ledger. | Handover QA-06 | None |

**Sprint 0 exit:** `verify_release_gate.sh` exits `0` on the signed release APK, and the share-while-locked test passes.

### Sprint 1: Cryptography and data protection (about 2 weeks)

| # | Task | Finding | Gate |
| :- | :--- | :--- | :--- |
| 1.1 | 6-digit PIN minimum. Persistent lockout with boot-ID handling. Unit tests for backoff and reboot. | H-1 | Approval required if PIN storage changes |
| 1.2 | Raise PIN KDF to 600k PBKDF2 iterations or memory-hard KDF, with a one-time migration on next unlock | H-1 | Crypto: approval required |
| 1.3 | SQLCipher with a Keystore-wrapped key. One-time migration from plaintext. Verify no SQLite header in the database file. | H-3 | Crypto: approval required |
| 1.4 | Vault v2: 600k PBKDF2, 64 KB streaming, v1 import preserved | H-2 | KDF change: approval required |
| 1.5 | Redactor detectors for JWT, PEM, cloud keys, SSN, PAN, Aadhaar, Luhn cards, with boundary tests | H-9 | None |
| 1.6 | Replace `String.hashCode()` identifiers with SHA-256 digests in `PolicyEngine` | M-2 | None |
| 1.7 | Remove or migrate AES/CBC code | M-3 | None |
| 1.8 | Make reset transactional. Add kill-mid-reset test. | M-1 | None |

**Sprint 1 exit:** raw database contains no plaintext, vault round-trips at 600k, redaction tests pass, and reset survives a process kill.

### Sprint 2: Honest features and product truth (about 2 weeks)

| # | Task | Finding | Gate |
| :- | :--- | :--- | :--- |
| 2.1 | Decide: real embeddings (handover QA-08) or rename to "keyword and hashed-vector search" | H-7 | Model addition: approval required |
| 2.2 | Show the actual AI tier in the UI. Remove tier copy that promises AI the build cannot run. | H-8 | None |
| 2.3 | Audit every user-visible claim against the build. Create a copy sheet. | H-10 | None |
| 2.4 | Permission review: justify or remove each sensitive permission. Add rationale screens. | H-5 | Permission removal: none. Permission addition: approval. |
| 2.5 | Decode and verify `dataExtractionRules` | M-5 | None |
| 2.6 | Remove Compose tooling and `material-icons-extended` from release | L-1, M-4 | None |
| 2.7 | Log review: strip verbose logging from release | M-7 | None |

**Sprint 2 exit:** every claim in the UI is verified against the build, and the tier badge matches what runs on the test device.

---

## 6. Development Roadmap

Version numbers follow the handover. Each phase ends with a tester-facing milestone and exit criteria. Human approval is required at each phase boundary.

### v1.0.1-rc1: Secure release candidate (weeks 1–3)
- Sprints 0 and 1 complete.
- **Milestone:** closed internal testing (about 5 testers, sideloaded, signed APK).
- **Exit:** gate passes on signed APK; AppLock instrumentation tests pass; PIN lockout verified across reboot; manual tests T-1 through T-8 pass (Section 8).

### v1.1.0: Encrypted data and honest copy (weeks 4–6)
- Sprint 2 complete. SQLCipher and vault v2 live.
- **Milestone:** closed beta (about 30 testers, Play internal track).
- **Exit:** zero plaintext in database; vault export, wipe, and restore passes on three devices; no unverifiable copy remains.

### v1.2.0: Real on-device AI and search (weeks 7–10)
- Real tiered inference: `Tier 1` (Gemini Nano via ML Kit GenAI where supported) and `Tier 2` (LiteRT-LM or llama.cpp with sideloaded models). Real embeddings or the renamed search feature.
- Production PDF parsing (PdfBox-Android) and offline OCR for scans.
- **Milestone:** open beta.
- **Exit:** semantic retrieval Recall@3 of 0.85 or better (if embeddings ship); hybrid query under 50 ms at 5,000 chunks; PDF and OCR tests pass; tier badge matches runtime on all test devices.

### v2.0.0: Full ecosystem and store launch (weeks 11–14)
- Offline voice (whisper.cpp or Sherpa-ONNX, sideloaded model).
- Skill sandbox and signed skill registry (Ed25519 with Keystore support checked per API level).
- Ambient triggers without usage-stats permission.
- Document scanner (CameraX and offline OCR; new `CAMERA` permission requires approval).
- Signed APK and AAB, GitHub Release, Google Play listing, F-Droid FOSS flavor (no Google Play Services or ML Kit dependencies in that flavor).
- **Milestone:** public release.
- **Exit:** 100% airplane-mode end-to-end pass on a Pixel and a mid-tier device; zero Play Console policy warnings; base AAB under 25 MB without sideloaded models.

### v2.1 onward: Quality and reach
- **Accessibility:** TalkBack and font-scale audit, minimum touch targets, contrast checks. Target WCAG 2.2 AA for all screens.
- **Localization:** string extraction for all user-visible copy, with the first additional language chosen from user data.
- **Performance budgets:** cold start under 1.5 s on the mid-tier device; no dropped frames on the chat screen; memory ceiling set during Sprint 0.
- **Testing:** Macrobenchmark and Baseline Profile generation; Compose screenshot tests for the main screens; a nightly instrumentation run on a managed Gradle device.
- **Data hygiene:** scheduled retention cleanup verified by test; user-visible data export in plain format for portability.
- **Observability without telemetry:** a privacy-safe local diagnostics bundle that the user exports manually. No analytics or crash-reporting SDK.
- **Maintenance:** monthly dependency and security audit, Target SDK upgrade workflow on each Android release.

---

## 7. Process Recommendations

1. **Keep the release gate on every build, including tester builds.** It caught four real defects in this review. Run it in CI on every tag.
2. **Stop shipping debug APKs to testers.** Use the signed release-candidate build for all testing.
3. **Add a copy review to every release.** Each user-visible claim gets a test ID that proves it, or it is removed.
4. **Require approval gates in code review.** The handover's Section 1.3 gates are the right list. Make the review checklist mirror it.
5. **Keep a defect ledger** with the finding IDs in this report, so regressions are traceable.

---

## 8. Manual Test Checklist (for a Tester with a Device)

Run these on at least one Pixel-class device on Android 16 and one mid-tier device on Android 10 (minSdk 29). Record the device model, Android version, and build hash for each run.

| ID | Test | Expected result | Status |
| :- | :--- | :--- | :--- |
| T-1 | Fresh install, onboarding, accept consent | Consent recorded; no network traffic (verify with airplane mode on) | Not run |
| T-2 | Enable AppLock with a 4-digit PIN | **Should be rejected** (minimum is 6 after Sprint 0) | Not run |
| T-3 | Lock the app. Long-press the assist gesture to open the overlay. Try voice input and a command. | Overlay shows the lock screen; voice and commands are blocked; screenshots are blocked | Not run |
| T-4 | Lock the app. Share a text file and an image into AgentDesk from another app. | Nothing is ingested until unlocked | Not run |
| T-5 | Enter the wrong PIN 5 times | Lockout starts at 30 s, doubles each time, caps at 15 min | Not run |
| T-6 | Enter the wrong PIN 5 times, then reboot the device, then try again | Lockout still applies after reboot | Not run |
| T-7 | Create a note with text that looks like an API key and a card number. Search for it. | Secret is redacted in audit and in search snippets | Not run |
| T-8 | Open the health screen with no consent | No health data is collected or displayed | Not run |
| T-9 | Deny location permission. Open the ambient or sun-time feature. | Shows "unavailable"; does not show sunrise or sunset times | Not run |
| T-10 | Export an encrypted vault. Restore with the wrong password, then the right one. | Wrong password is rejected with a clear message; correct password restores everything | Not run |
| T-11 | Export a vault with about 40 MB of notes on a mid-tier device | No crash, no ANR | Not run |
| T-12 | Start a reset. Force-stop the app mid-reset. Reopen. | App recovers, or shows the recovery path; no crash loop | Not run |
| T-13 | Open the chat with the AI tier shown as Tier 1 or 2 on a device without the model | The tier badge is accurate, or the feature says it is unavailable | Not run |
| T-14 | Search for a synonym of a note's wording (for example, "car" for "automobile") | Result matches the current search type; the UI does not claim semantic search if it is keyword-only | Not run |
| T-15 | Turn on TalkBack and 200% font scale. Walk through onboarding and chat. | All controls are reachable and labeled; no text is clipped | Not run |
| T-16 | Rotate the device during an active chat and an import | No data loss; no duplicate operations | Not run |
| T-17 | Fill the device storage to under 500 MB free. Import a model file. | Clear error; no partial file left behind | Not run |
| T-18 | Check Settings → Apps → AgentDesk → Permissions | Every permission listed has a reason the user can see in the app | Not run |

**How to report a finding:** record the test ID, device, Android version, build hash, steps, expected result, actual result, and a screen recording. Link it to a finding ID in this report, or open a new one.

---

## 9. Open Questions for the Product Owner

1. Is "semantic search" a must-have for v1.2, or can the feature launch as keyword and hashed-vector search?
2. Which AI tier is the minimum for launch? If it is Tier 2 with sideloaded models, the onboarding flow needs a model-download step.
3. Which sensitive permissions are essential? Contacts, calendar, and media audio each need a user-facing reason.
4. Is the "device health" feature intended to be a health feature in the regulatory sense? If so, the privacy and consent requirements are stricter.
5. Who will sign the release keystore, and where will it be stored? It must stay outside the repository.
6. Which store is the first launch target? Google Play and F-Droid have different dependency rules.
