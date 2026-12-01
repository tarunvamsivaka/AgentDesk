# Contributing to AgentDesk

Thank you for your interest in contributing to AgentDesk! We are building an offline, sovereign on-device personal AI assistant that respects human privacy and dignity.

To maintain the absolute trust our users place in us, every contribution must adhere to the engineering standards and non-negotiable security invariants outlined below.

---

## 1. Non-Negotiable Invariants

Before writing any code, every contributor must understand and accept these 6 architectural invariants. **Pull requests violating any of these invariants will be rejected immediately**:

1. **Zero Cloud Egress**:
   - The base application must **never** declare `android.permission.INTERNET`, open raw network sockets, instantiate HTTP clients (`OkHttp`, `Retrofit`, `Ktor`, `HttpURLConnection`), or embed remote analytics/telemetry SDKs.
   - `ZeroCloudEgressVerificationTest` must pass unmodified on every change.
2. **Deterministic Policy Gate**:
   - Every agent command, tool proposal, or ambient suggestion **must** pass through `PolicyEngine.evaluate()` before execution. No internal shortcuts or debug bypasses are permitted.
3. **Forbidden Intents Stay Forbidden**:
   - The 10 forbidden intents (`message.send_sms_silent`, `call.place_silent`, `app.install_silent`, `file.delete_silent`, `accessibility.automate`, etc.) are permanently immutable and must never be conditionally bypassed.
4. **Human-in-the-Loop for External Actions**:
   - Any action affecting external parties (SMS, phone calls, emails, calendar invites) must launch native Android intent flows (`smsto:`, `tel:`, `mailto:`) requiring explicit user review and tap. No silent execution.
5. **Redact Before Persistence**:
   - All user text, contact names, phone numbers, email addresses, and payment tokens must pass through `Redactor` prior to being written to Room, DataStore, or logs.
6. **Immutable Audit Trail**:
   - Every policy decision and tool execution must be recorded in Room `AuditDao` with deterministic HMAC-SHA256 integrity digests.

---

## 2. Development Setup

### 2.1 Prerequisites
- **JDK**: Java Development Kit 17 (Azul Zulu 17 or OpenJDK 17 recommended).
- **Android SDK**: compileSdk 36, targetSdk 35, minSdk 29.
- **Gradle**: Uses the bundled Gradle wrapper (`./gradlew` or `.\gradlew.bat`).
- **Android Studio**: Ladybug / Koala or newer recommended with Kotlin 2.0+ support.

### 2.2 Building the Project
```bash
# Clone the repository
git clone https://github.com/tarunvamsivaka/AgentDesk.git
cd AgentDesk

# Optional: In sandboxed or read-only home environments, set a writable Gradle home
# export GRADLE_USER_HOME="$PWD/.agentdesk-tmp/gradle-home"

# Verify dependencies and run static analysis
./gradlew lintDebug

# Execute all unit tests across all 14 modules
./gradlew testDebugUnitTest

# Assemble debug APK
./gradlew assembleDebug
```

---

## 3. Code Style & Architecture Guidelines

### 3.1 Strict Layering Hierarchy
AgentDesk strictly enforces a one-way unidirectional dependency graph:
```
:app ──> :feature:* ──> :agent / :tools / :knowledge ──> :core:*
```
- No upward dependencies.
- No circular dependencies.
- No feature module may depend on another sibling feature module (use `:core:common` or shared interfaces).

### 3.2 Kotlin & Compose Standards
- **Idiomatic Kotlin**: Use immutable data structures (`val`), data classes, and sealed interfaces for state.
- **Coroutines & Dispatchers**: Inject dispatchers (`@IoDispatcher`, `@DefaultDispatcher`). Never hardcode `Dispatchers.IO` or block the main thread.
- **Compose UI**:
  - Always provide accessible semantics (`Modifier.semantics`, `contentDescription`, `heading()`).
  - Maintain minimum 48x48dp clickable touch targets.
  - Test all components against TalkBack screen readers and high-contrast dark theme.
- **Zero Raw Strings**: All user-facing copy must reside in `res/values/strings.xml` to support local localization.

---

## 4. Testing Requirements

Every functional PR must be accompanied by comprehensive unit tests:
1. **Regression Tests**: Any bug fix must include a regression test that reproduced the failure prior to the patch.
2. **Negative Tests**: Security-sensitive paths require negative test cases (malformed JSON, oversized buffers, unauthorized permissions, path traversal attempts).
3. **Red-Team Injection Suite**: When modifying prompts, knowledge retrieval, or tool pipelines, verify that all 22 test suites in `agent/src/test/java/com/agentdesk/agent/prompt/RedTeamPromptInjectionTest.kt` pass with 0 regressions.
4. **Deterministic Testing**: Tests must never rely on real system clocks (inject test schedulers or fixed timestamps) or thread sleeps.

---

## 5. Commit & Pull Request Workflow

### 5.1 Conventional Commits
All commit messages must follow the Conventional Commits specification:
```
type(scope): short description in imperative mood

[optional body explaining context and verification]

[optional footer(s)]
```
**Allowed types:**
- `feat`: A new user-facing capability or tool.
- `fix`: A bug fix or security remediation.
- `test`: Adding or updating test cases.
- `docs`: Documentation updates or additions.
- `refactor`: Code change that neither fixes a bug nor adds a feature.
- `chore`: Dependency updates, build script adjustments, or CI maintenance.

*Example:* `feat(phase-4): implement hybrid vector and lexical rrf retrieval`

### 5.2 Pre-PR Submission Checklist
Before opening a pull request, run this verification checklist locally:
- [ ] `./gradlew lintDebug` exits with code 0 (zero errors).
- [ ] `./gradlew testDebugUnitTest` passes 100% across all 14 modules.
- [ ] `ZeroCloudEgressVerificationTest` passes unmodified.
- [ ] `RedTeamPromptInjectionTest` passes with zero regressions.
- [ ] Merged manifest contains exactly 0 `android.permission.INTERNET` declarations.
- [ ] No hardcoded secrets, private keys, or API tokens committed.
- [ ] Commit history is clean with atomic conventional commits.

---

## 6. Security & Vulnerability Reporting

If you discover a security vulnerability or bypass of AgentDesk's privacy invariants, please **do NOT report it as a public GitHub issue**.

Follow our responsible disclosure process outlined in [SECURITY.md](docs/SECURITY.md) or email our dedicated security team directly at:
```
security@agentdesk.local
```
We acknowledge all submissions within 24 hours and provide bug bounty recognition under our Vulnerability Reward Program.
