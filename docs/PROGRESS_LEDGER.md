# AgentDesk Strategic Progress Ledger (State Spine)

> **Persistent Execution Memory & Milestone Tracking**  
> Managed under the `loop-engineering` autonomous agent control standard.
> Baseline: static security audit of `app-release-unsigned.apk` (v0.1.0-mvp).

---

## 1. Milestone Tracking Matrix

| Phase | Milestone | Focus Areas | Timeline | Status |
| :--- | :--- | :--- | :--- | :--- |
| **Phase 0** | **Stabilize & Sign** | Keystore scaffolding, CI SBOM & apksigner, R8 log strip, `SECURITY.md`, threat model | Weeks 0–2 | **COMPLETED & VERIFIED** |
| **Phase 1** | **Harden** | SQLCipher DB encryption, 600k PBKDF2 vault, provenance tagging, red-team injection corpus | Months 1–3 | **COMPLETED & VERIFIED** |
| **Phase 2** | **Beta** | Fast capture, offline SLM fallback, local diagnostics bundle, TalkBack accessibility | Months 3–6 | Next Milestone |
| **Phase 3** | **Public Launch (v1.0)** | Play Store Data Safety, external security audit, reproducible builds, compliance | Months 6–9 | Scheduled |
| **Phase 4** | **Intelligence & Ecosystem** | Hybrid vector+lexical RRF retrieval, multimodal, sandboxed plugin/skill architecture | Months 9–15 | Scheduled |
| **Phase 5** | **Scale & Sustain** | Optional E2E encrypted sync, multi-device form factors, open-core sustainability | Months 15+ | Scheduled |

---

## 2. Phase 0 Detailed Task Breakdown (Stabilize & Sign)

- [x] **Task 0.1: Release Keystore Scaffolding & Documentation**
  - [x] Create generation scripts (`scripts/generate_release_keystore.bat`, `scripts/generate_release_keystore.sh`).
  - [x] Document key parameters (RSA 4096-bit, PKCS12, 25-yr validity) and air-gapped backup protocols in `docs/RELEASE_SIGNING.md`.
  - [x] Document signing certificate SHA-256 fingerprint in `README.md`.
- [x] **Task 0.2: R8 ProGuard Log Stripping & Diagnostic Hygiene**
  - [x] Add `-assumenosideeffects` rules in `app/proguard-rules.pro` for `android.util.Log` (v, d, i) and `Throwable.printStackTrace()`.
  - [x] Ensure release APK eliminates runtime debug logging without affecting error handling.
- [x] **Task 0.3: Artifact Packaging Exclusions**
  - [x] Add packaging exclusions in `app/build.gradle.kts` for `DebugProbesKt.bin` and VCS metadata.
  - [x] Verify release artifacts do not bundle internal debugging binaries.
- [x] **Task 0.4: CI/CD Pipeline Automation (Gatekeeping)**
  - [x] Update `.github/workflows/ci.yml` with manifest export / permissions audit gate.
  - [x] Update `.github/workflows/release.yml` with `apksigner verify` check and automated dependency SBOM generation.
- [x] **Task 0.5: Security Policy & Responsible Disclosure**
  - [x] Author `SECURITY.md` defining supported versions, non-negotiable invariants, vulnerability reporting process, and 48-hour SLA.
- [x] **Task 0.6: Agent Threat Model & Capability Architecture**
  - [x] Author `docs/THREAT_MODEL.md` documenting hostile sources, 3 capability tiers (Read-Only, Local-Write, Externally Visible), provenance tagging, and non-model confirmation UI.

---

## 3. Phase 1 Detailed Task Breakdown (Harden) — COMPLETED

- [x] **Task 1.1: Data Protection & Local Storage Encryption**
  - [x] Upgrade vault export PBKDF2 iterations to 600,000 rounds with versioned header (`AGENTDESK_VAULT_V2`) in `VaultManager.kt` while preserving backward compatibility for V1 (100,000 rounds).
  - [x] Audit and guarantee exclusive use of AES-256-GCM in `KeyStoreManager.kt` and `VaultManager.kt`, programmatically rejecting CBC/ECB block modes and unauthenticated paddings.
  - [x] Upgrade AppLock PIN to 100,000 PBKDF2 rounds with exponential lockout policy (5 failures -> 30s delay, doubling on subsequent failures) and legacy 10k PIN auto-upgrade.
  - [x] Implement `SecureWindowProtection()` applying `WindowManager.LayoutParams.FLAG_SECURE` to prevent screenshot leaks, recents thumbnail caching, and screen scraping on `LockScreen`, PIN entry, and Vault dialogs.
- [x] **Task 1.2: Agent Safety & Provenance Tagging Implementation**
  - [x] Define `DataProvenance { USER_DIRECT, TRUSTED_APP_DATA, UNTRUSTED_EXTERNAL }` enum and integrate into `KnowledgeChunk`, `SemanticWindowChunker`, and ingestion pipelines.
  - [x] Enforce `<untrusted_document_context source="...">` prompt delimiter isolation and explicit instruction disregard directives in `PromptPrefixCatalog.kt`.
  - [x] Update `PolicyEngine.kt` and `CommandGateway.kt` ensuring `UNTRUSTED_EXTERNAL` text can never auto-execute Tier 3 tools (`SMS_DRAFT`, `DIAL_NUMBER`, `EMAIL_DRAFT`, `CALENDAR_CREATE`, `SET_ALARM`, `SET_TIMER`) without mandatory user confirmation.
- [x] **Task 1.3: Input & Component Hardening**
  - [x] Hardened `ShareReceiverActivity.kt` and `LibraryImportController.kt`: reject `file://` URIs and validate canonical paths to prevent confused deputy directory traversal into private directories (`databases/`, `shared_prefs/`).
  - [x] Implement isolated quarantine copying (`context.cacheDir/ingest_quarantine/`) with 25 MB copy cap and magic-byte header validation (`PK\x03\x04` for DOCX, `%PDF-` for PDF, UTF-8 for Markdown/text, image headers).
  - [x] Enforce ZIP-bomb protection (max 25 MB compressed, max 50 MB uncompressed, max 100:1 ratio, max 1,000 entries) and disable external entities (XXE) in `DocxTextExtractor.kt`.
- [x] **Task 1.5: Red-Team & Verification Suite**
  - [x] Construct automated red-team indirect prompt injection test suite (`RedTeamPromptInjectionTest.kt`) with 42 attack vectors across 5 categories (Jailbreaks, XML Delimiter Escapes, Tool Redirection, Hidden Ingestion Exfiltration, PII/Credential Obfuscation).
  - [x] Verify full regression pass across all 13 modules: **487 tests executed, 487 passed (100% success rate)**.

---

## 4. Next Milestone: Phase 2 (Beta - Months 3–6)

- [ ] **Task 2.1: Product Completion & Fast Capture**
  - [ ] Quick-note, share-to-AgentDesk, and offline widget actions.
  - [ ] Knowledge library import (files, PDFs, Markdown) with clear per-item privacy controls.
  - [ ] Visible, editable list of custom user rules with test mode.
  - [ ] Human-readable audit log history with export capability.
- [ ] **Task 2.2: Universal Intelligence Baseline**
  - [ ] Strategy-based on-device SLM provider (`OnDeviceInferenceProvider`) with ML Kit GenAI Prompt API and 4-bit quantized local fallback.
  - [ ] Hardware-aware evaluation harness and battery/thermal governor.
- [ ] **Task 2.3: Accessibility & Localization**
  - [ ] Full TalkBack accessibility, large text support, and high-contrast color validation.
  - [ ] Externalized string resources for multi-language localization.

---

## 5. Verification Checkpoint & Evidence

| Verification Gate | Command | Expected Result | Verified Status |
| :--- | :--- | :--- | :--- |
| Global Test Suite (13 Modules) | `./gradlew testDebugUnitTest` | 487 tests passed, 0 failures | **PASS (100%)** |
| Red-Team Prompt Injection Suite | `./gradlew :agent:testDebugUnitTest --tests "*RedTeam*"` | 22 tests passed (42 threat vectors) | **PASS (100%)** |
| Core Security & Vault Suite | `./gradlew :core:security:testDebugUnitTest` | 61 tests passed | **PASS (100%)** |
| Zero-Cloud Egress Invariant | `./gradlew :core:security:testDebugUnitTest --tests "*ZeroCloud*"` | 0 network permissions declared | **PASS (100%)** |
| Ingestion & Quarantine Suite | `./gradlew :knowledge:testDebugUnitTest :app:testDebugUnitTest` | 144 tests passed | **PASS (100%)** |
| Release ProGuard Log Strip | `app/proguard-rules.pro` inspection | `-assumenosideeffects` active | **PASS** |
