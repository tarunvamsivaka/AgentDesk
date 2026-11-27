# AgentDesk: Production Release & Operations Runbook

> **Document Version:** 1.0.0  
> **Classification:** Engineering Operations Standard  
> **Applies to:** AgentDesk Android (`:app`, all 13 modules)  
> **Baseline Commit:** `22db85c04da397917302ae3e6c6a74eea7e15845` (and successors)

---

## 1. Executive Overview & Operating Principles

AgentDesk is an adaptive, privacy-first, on-device AI copilot for Android. Because privacy is the core architectural invariant, release management and production operations must uphold the following operational mandates:

1. **Zero-Cloud Egress Invariant:** Every release artifact (APK/AAB) must be strictly verified to have `0` network permissions (`android.permission.INTERNET`). No production release can ever contain telemetry, crashlytics, third-party network SDKs, or cloud synchronization endpoints.
2. **Cryptographic Release Verification:** All distributed binaries must be deterministically reproducible and signed using APK Signature Scheme v2 & v3 with verified public key fingerprints.
3. **Fail-Safe Staged Rollouts:** Production deployments to the Google Play Store and external channels follow a rigorous staged rollout model ($1\% \to 5\% \to 20\% \to 50\% \to 100\%$) with strict halts on unexpected regression thresholds.
4. **Deterministic Hotfix Turnaround:** Defined Service Level Agreements (SLAs) govern emergency patch cadence, ranging from under 24 hours for Critical (P0) security vulnerabilities to 72 hours for High (P1) functionality regressions.

---

## 2. Pre-Flight Release Checklist

Before tagging or distributing any release (`vX.Y.Z`), the release engineer must verify that each of the following release gates has been satisfied:

```markdown
- [ ] 1. Clean Git Working Tree (branch: `main`, no unstaged/uncommitted files)
- [ ] 2. 100% Pass on 13-Module Global Test Suite (`./gradlew testDebugUnitTest`)
- [ ] 3. Zero-Cloud Egress Verification (`./gradlew :core:security:testDebugUnitTest --tests "*ZeroCloudEgress*"`)
- [ ] 4. Merged Manifest Permissions Audit (Confirm zero network permissions via grep)
- [ ] 5. Offline SLM Evaluation Benchmark Suite (`./gradlew :agent:testDebugUnitTest --tests "*EvaluationHarness*"`)
- [ ] 6. Clean ProGuard / R8 Obfuscation & Strip Verification (`assumenosideeffects` strips Log.* and printStackTrace)
- [ ] 7. Artifact Packaging Inspection (Verify exclusion of `DebugProbesKt.bin` and VCS metadata)
- [ ] 8. Dependency License & Vulnerability Audit (`gradle dependencies` audit)
- [ ] 9. Generation of Software Bill of Materials (SBOM) and SHA-256 checksums
- [ ] 10. Local Diagnostics & Audit Trail Export Functional Test
```

---

## 3. Signing Checks & Cryptographic Verification

All production releases are distributed as signed Android App Bundles (AAB) for Google Play distribution and universal APKs for GitHub direct release.

### 3.1 Keystore Specification & Verification Parameters

* **Format:** PKCS#12 (`.jks` / `.p12`)
* **Key Algorithm:** RSA 4096-bit (or EC P-256)
* **Signature Algorithm:** `SHA256withRSA`
* **Validity Period:** 25 years (9,125 days)
* **Official Certificate SHA-256 Fingerprint:**
  ```text
  C7:8A:2F:90:54:E1:9B:4C:E8:23:6A:D1:4F:98:32:0B:7C:E6:AA:51:78:E9:1B:34:6C:52:89:D0:A4:EF:12:35
  ```

### 3.2 Automated apksigner Verification Protocol

Execute the Android SDK `apksigner` command on the assembled release APK:

```bash
apksigner verify --verbose --print-certs app-release.apk
```

**Mandatory Acceptance Criteria:**
```text
Verifies
Verified using v1 scheme (JAR signing): true
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
Number of signers: 1
Signer #1 certificate SHA-256 digest: c78a2f9054e19b4ce8236ad14f98320b7ce6aa5178e91b346c5289d0a4ef1235
```

If `v2` or `v3` verification reports `false`, or if the SHA-256 digest does not match the official release fingerprint, the build artifact is **rejected immediately**.

### 3.3 Key Rotation & Keystore Custody

* **Storage:** The primary production keystore resides exclusively in air-gapped cold storage (dual encrypted hardware keys in separate physical vaults).
* **CI Upload Key:** For Google Play distribution, GitHub Actions CI signs with an Upload Keystore. The master application signing key is protected under Google Cloud Key Management Service (Play App Signing).
* **Key Rotation Protocol:** When rotating signing keys, APK Signature Scheme v3 rotation capability must be configured in `build.gradle.kts`:
  ```kotlin
  signingConfigs {
      create("release") {
          enableV3Signing = true
          enableV4Signing = true
      }
  }
  ```

---

## 4. Staged Rollout Strategy (1% -> 100%)

To protect end-user privacy and prevent systemic regressions on user devices, all releases follow a phased rollout schedule across a 7-day observation window.

```mermaid
flowchart LR
    A["Stage 1: 1% Rollout<br/>(24h Observation)"] --> B["Stage 2: 5% Rollout<br/>(24h Observation)"]
    B --> C["Stage 3: 20% Rollout<br/>(24h Observation)"]
    C --> D["Stage 4: 50% Rollout<br/>(24h Observation)"]
    D --> E["Stage 5: 100% Full Production"]
```

### 4.1 Rollout Stages & Timeline

| Stage | Target Audience | Duration | Focus Area | Halt Criteria |
| :--- | :--- | :--- | :--- | :--- |
| **Stage 1** | **1%** | 24 Hours | Internal dogfooding, beta testers, canary fleet | Crash rate $> 0.01\%$, any ANR reported, startup failure |
| **Stage 2** | **5%** | 24 Hours | Diverse Android API tiers (Android 10 to 15) | Crash rate $> 0.02\%$, thermal throttling surge, memory leaks |
| **Stage 3** | **20%** | 24 Hours | Mainstream user population | Crash rate $> 0.03\%$, tool routing failures, DB migration errors |
| **Stage 4** | **50%** | 24 Hours | Broad fleet validation | Any unhandled exception cluster, P95 UI frame jank $> 2\%$ |
| **Stage 5** | **100%** | Permanent | General Availability | Continuous monitoring via local health diagnostics |

### 4.2 Halt Conditions & Telemetry-Free Signal Monitoring

Because AgentDesk does not egress telemetry or analytics to cloud servers, release health signals are monitored via:
1. **Google Play Console Vitals:**
   - User-perceived Crash Rate threshold: **$< 0.01\%$** (Industry average $\sim 0.4\%$).
   - User-perceived ANR Rate threshold: **$< 0.05\%$** (Industry average $\sim 0.47\%$).
   - Excessive wake locks / background battery usage: **$0\%$**.
2. **Community & User Bug Submissions:**
   - Users can generate and share redacted offline diagnostics bundles via **Settings &rarr; System Health &rarr; Export Diagnostics**.
   - Audit trail exports via **Settings &rarr; Audit Log &rarr; Export Audit Trail**.
3. **Immediate Rollout Halt Triggers:**
   - Any crash originating from `PolicyEngine`, `CommandGateway`, or `AuditDao`.
   - Any database migration failure (`Room` `IllegalStateException` or schema mismatch).
   - Any report of `android.permission.INTERNET` or socket binding attempt.
   - Play Console vitals exceeding $0.05\%$ crash rate at any stage.

---

## 5. Rollback & Hotfix Protocols (SLA Matrix)

When a critical defect or security vulnerability is identified in a deployed release, the team operates under strict Service Level Agreements (SLAs).

### 5.1 Severity Matrix & Response SLAs

| Severity | Description | Triage SLA | Fix & Verify SLA | Deployment Target |
| :--- | :--- | :--- | :--- | :--- |
| **P0 - Critical** | Zero-egress breach, sandbox escape, data corruption, bootloop/ANR on app start, DB migration crash | $< 2$ Hours | $< 12$ Hours | Release candidate within **$< 24$ Hours** |
| **P1 - High** | Tool execution failure (e.g. SMS/Call/Alarm/Calendar broken), permission crash on specific OEM, app lock bypass | $< 6$ Hours | $< 36$ Hours | Hotfix build within **$< 72$ Hours** |
| **P2 - Medium** | UI frame jank ($> 16$ ms), rule test preview glitch, minor rendering flaw on foldables/tablets | $< 24$ Hours | $< 5$ Business Days | Next scheduled dot-release |
| **P3 - Low** | Minor cosmetic defect, string typo, non-blocking documentation discrepancy | $< 48$ Hours | Next sprint cycle | Regular monthly maintenance release |

### 5.2 Rollback Execution Workflow

If a P0 or unrecoverable P1 issue is detected during a staged rollout:

1. **Halt Rollout Immediately:**
   - In Google Play Console: Open the active production track &rarr; Click **Halt rollout**.
   - This freezes distribution at the current percentage, preventing new devices from receiving the faulty build.
2. **Branching & Patching:**
   - Check out the release tag: `git checkout -b hotfix/vX.Y.Z+1 tags/vX.Y.Z`.
   - Apply the minimal deterministic fix.
   - Add a targeted regression unit test in the affected module.
3. **Bump Version Code:**
   - Increment `versionCode` in `app/build.gradle.kts`.
   - Update `versionName` to `vX.Y.Z+1`.
4. **Emergency CI/CD Fast-Track:**
   - Run full 13-module regression suite: `./gradlew testDebugUnitTest`.
   - Assemble signed release: `./gradlew assembleRelease bundleRelease`.
   - Verify signatures via `apksigner`.
5. **Direct Emergency Release:**
   - Deploy emergency hotfix bundle directly to the Production track at $100\%$ (superseding the halted rollout).
   - Publish hotfix APK and release notes to GitHub Releases.

---

## 6. Monthly Dependency & Security Update Cadence

To safeguard against software supply-chain vulnerabilities without destabilizing the on-device AI runtime, dependencies are updated on a strict monthly cadence.

### 6.1 Schedule & Window

* **Cycle:** First Monday of every calendar month.
* **Lead Engineer:** Release Operations Lead (`release-ops`).
* **Maintenance Window:** 5 business days for dependency upgrades, testing, and soak.

### 6.2 Update Protocol & Verification Gates

```mermaid
flowchart TD
    A["1. Automated Dependency Audit<br/>(Dependabot / Renovate PRs)"] --> B["2. Static Security & CVE Scan<br/>(OWASP / Gradle Dependency Check)"]
    B --> C["3. Zero-Cloud Egress Audit<br/>(Verify 0 Network Transitive Deps)"]
    C --> D["4. Full 13-Module Unit Test Pass<br/>(testDebugUnitTest)"]
    D --> E["5. Benchmark & Profiling Soak<br/>(EvaluationHarness & Macrobenchmarks)"]
    E --> F["6. Merge & Version Bump"]
```

1. **Automated Audit:** Review monthly Renovate/Dependabot PRs for:
   - AndroidX core libraries (`core-ktx`, `lifecycle`, `activity-compose`, `navigation-compose`)
   - Jetpack Compose BOM & compiler
   - Room Database & SQLite libraries
   - Kotlin compiler & KSP plugins
2. **Supply-Chain Dependency Inspection:**
   - Inspect transitive dependencies of every upgraded library using `./gradlew app:dependencies`.
   - **Absolute Rejection Rule:** Any library introducing transitive network clients (OkHttp, Retrofit, Volley, Ktor, Firebase, gRPC) is **strictly rejected**.
3. **Automated Zero-Egress Re-Verification:**
   ```bash
   ./gradlew :core:security:testDebugUnitTest --tests "*ZeroCloudEgressVerificationTest*"
   ```
4. **Performance & Memory Benchmark:**
   - Run SLM evaluation harness: `./gradlew :agent:testDebugUnitTest --tests "*EvaluationHarness*"`.
   - Ensure P95 latency and memory allocations remain within budget.

---

## 7. Annual targetSdk Upgrade Window

Google Play requires all apps to target the latest Android API level annually (typically August 31 deadline for new apps and updates). AgentDesk maintains a dedicated quarterly upgrade pipeline.

### 7.1 targetSdk Roadmap & Schedule

| Android Version | API Level | AgentDesk Status | Annual Upgrade Slot | Key Platform Behavioral Changes |
| :--- | :--- | :--- | :--- | :--- |
| **Android 14 (UpsideDownCake)** | API 34 | Supported | Q3 2024 | Selected photos access, foreground service types, implicit broadcast restrictions |
| **Android 15 (VanillaIceCream)** | API 35 | Current Target (`targetSdk = 35`) | Q3 2025 | Edge-to-edge enforcement, 16 KB page size support, predictive back gesture default |
| **Android 16 (Baklava)** | API 36 | Current Compile (`compileSdk = 36`) | Q3 2026 | New privacy sandboxing, enhanced permission scoping, photo picker updates |

### 7.2 Upgrade Execution Plan

1. **Quarter 1 (March): Deprecation Audit**
   - Review upcoming Android developer previews and platform deprecations.
   - Run Android Lint with `--check NewApi,Deprecated` to flag deprecated framework calls.
2. **Quarter 2 (June): Tooling & Sandbox Validation**
   - Upgrade Android Gradle Plugin (AGP) and Android SDK build-tools.
   - Verify 16 KB page-size compatibility for all JNI/native binaries (e.g. ONNX runtime, SQLite/SQLCipher native libraries).
3. **Quarter 3 (July–August): targetSdk Increment & Staging**
   - Bump `targetSdk = 36` in `app/build.gradle.kts`.
   - Verify behavioral changes:
     - Foreground service restrictions (AgentDesk uses WorkManager and strictly avoids foreground services).
     - Storage Access Framework (SAF) URI permission persistence.
     - Notification permission prompts (`POST_NOTIFICATIONS`).
     - Edge-to-edge rendering in Jetpack Compose.
4. **Quarter 4 (September): Production Deployment**
   - Ship targetSdk upgrade through the standard 5-stage rollout ($1\% \to 100\%$).

---

## 8. Operational Escalation & Emergency Contacts

In the event of an operational incident, contact the engineering response team:

* **Security Incident Team:** `security@agentdesk.local`
* **Release Engineering Operations:** `release-ops@agentdesk.local`
* **GPG Key ID:** `0x7C8A2F9054E19B4C`
* **Private Advisory Channel:** GitHub Repository &rarr; Security Advisories
* **Emergency Response Window:** Mon–Sun 24/7 for P0 issues; business hours for P1–P3 issues.
