# Contributing to AgentDesk

Thank you for your interest in contributing to **AgentDesk**! AgentDesk is an adaptive, privacy-first, on-device AI copilot for Android. Because privacy, security, and deterministic safety are core invariants of the project, all contributions must adhere to the branching strategy, commit conventions, CI gates, and security policies described in this guide.

---

## Table of Contents
1. [Core Architectural References](#core-architectural-references)
2. [Branching Strategy](#branching-strategy)
3. [Commit Message Guidelines (Conventional Commits)](#commit-message-guidelines-conventional-commits)
4. [Pull Request Guidelines](#pull-request-guidelines)
5. [Continuous Integration (CI) Checks](#continuous-integration-ci-checks)
6. [Mandatory Security Review Gate](#mandatory-security-review-gate)
7. [Code Quality & Testing Standards](#code-quality--testing-standards)

---

## Core Architectural References

Before writing code or proposing architectural changes, please thoroughly review our foundational documents:
- **[docs/NON_NEGOTIABLE_CONSTRAINTS.md](file:///docs/NON_NEGOTIABLE_CONSTRAINTS.md)**: Details the permanently immutable security constraints, forbidden intents, zero-cloud egress guarantees, and Human-in-the-Loop (HITL) 24-hour confirmation expiration rules.
- **[docs/ARCHITECTURE.md](file:///docs/ARCHITECTURE.md)**: Outlines the strict 13-module one-way dependency graph, command pipeline (`CommandGateway` -> `RuleEngine` -> `PolicyEngine`), tool execution, and the tiered HMAC audit receipt chain.
- **[AGENTS.md](file:///AGENTS.md)**: Governs project rules, zero cloud egress policies, thread-safety standards (Dispatchers.IO), cryptographic rules (PBKDF2 / constant-time equality), Compose best practices, and test coverage expectations.

---

## Branching Strategy

All development on AgentDesk follows a structured branching workflow targeting the `main` branch. Direct commits to `main` are protected and strictly prohibited.

### Branch Types
- **`feature/<feature-name>`**: Used for developing new user-facing capabilities, agent behaviors, or tool integrations (e.g., `feature/custom-calendar-tool`, `feature/adaptive-tablet-layout`).
- **`fix/<issue-name>`**: Used for fixing bugs, regressions, or security vulnerabilities (e.g., `fix/sqlite-fts-escape-syntax`, `fix/intent-redirection-check`).
- **`chore/<chore-name>`**: Used for maintenance, dependency upgrades, build script updates, or documentation updates (e.g., `chore/bump-compose-bom`, `chore/renovate-config`).

### Workflow Rules
1. Branch from up-to-date `main`.
2. Keep branches focused on a single logical change or issue.
3. Regularly rebase against `origin/main` to resolve merge conflicts cleanly.
4. Ensure all unit tests and static analysis pass locally before creating a pull request.

---

## Commit Message Guidelines (Conventional Commits)

AgentDesk enforces the **Conventional Commits** specification (v1.0.0). Commit messages must follow this structured format:

```
<type>(<scope>): <short summary in imperative mood>

[optional body explaining context and architectural reasoning]

[optional footer(s), e.g., Closes #123]
```

### Allowed Types
- **`feat`**: A new feature for the user or agent engine.
- **`fix`**: A bug fix or defect correction.
- **`docs`**: Documentation updates (e.g., updates to `ARCHITECTURE.md`, `README.md`).
- **`refactor`**: Code refactoring that neither fixes a bug nor adds a feature.
- **`test`**: Adding new tests or correcting existing tests.
- **`chore`**: Build system changes, dependency updates, version bumps, or tool configuration.

### Common Scopes
- `policy`, `agent`, `security`, `audit`, `persistence`, `tools`, `knowledge`, `chat`, `settings`, `deps`, `ci`.

### Commit Message Rules
- Use lowercase imperative mood in the description (e.g., `feat(agent): add clock injection to habit prediction engine`, not `feat(agent): added clock injection...`).
- Do not end the subject line with a period.
- Separate subject from body with a blank line.
- Explain the *why* behind non-trivial changes, especially if touching security or cryptographic logic.

---

## Pull Request Guidelines

When submitting a Pull Request (PR):

1. **Target Branch**: Set base branch to `main`.
2. **PR Description**: Include a clear summary of changes, rationale, linked GitHub issue, and verification steps performed.
3. **Checklist**:
   - [ ] Conforms to the layered architecture (`:app` -> `:feature:*` -> `:agent`/`:tools`/`:knowledge` -> `:core:*`).
   - [ ] No circular dependencies introduced.
   - [ ] Database DAO operations and disk I/O run on `Dispatchers.IO`.
   - [ ] Unit tests added or updated with 100% pass rate.
   - [ ] Zero network requests or cloud telemetry introduced.
   - [ ] Passed local static analysis (`ktlintCheck`, `lintDebug`).

---

## Continuous Integration (CI) Checks

Every pull request triggers our automated GitHub Actions CI pipeline (`.github/workflows/ci.yml`). All checks must pass with zero failures before a PR can be merged:

1. **Security & Static Analysis Gate**:
   - **Zero-Cloud Egress Invariant Test**:
     ```bash
     ./gradlew :core:security:testDebugUnitTest --tests "com.agentdesk.core.security.ZeroCloudEgressVerificationTest"
     ```
   - **KtLint Formatting Check**:
     ```bash
     ./gradlew ktlintCheck
     ```
   - **Android Lint (Debug)**:
     ```bash
     ./gradlew lintDebug
     ```
   - **Semgrep SAST Analysis**: Scans for OWASP Top 10 mobile risks, insecure cryptographic implementations, and hardcoded secrets.
   - **Dependency Review**: Verifies no dependencies with known moderate-to-critical vulnerabilities are introduced.
2. **Unit & Tiered E2E Suites (All 13 Modules)**:
   - Full test run across all modules:
     ```bash
     ./gradlew testDebugUnitTest
     ```
3. **Artifact Assembly & ProGuard/R8 Verification**:
   - Validates that debug and release builds assemble cleanly:
     ```bash
     ./gradlew assembleDebug assembleRelease
     ```

---

## Mandatory Security Review Gate

> [!CAUTION]
> **Strict Security Approval Required Before Merge**
> 
> Any pull request that modifies any of the following sensitive subsystems **strictly requires mandatory review and signed approval from a designated Security Auditor** before it can be merged:
> 
> 1. **`PolicyEngine.FORBIDDEN_INTENTS`** (or any policy evaluation bypass in `agent/` or `core/`).
> 2. **Any `AndroidManifest.xml`** across all 13 modules (especially permissions, exported components, intent-filters, or application flags).
> 3. **Any code under `core/security/`** (including `KeyStoreManager`, biometric authentication, cryptographic hashing, PBKDF2 parameters, and `AppLock`).
> 4. **Any code under `core/persistence/audit/`** (including `AuditDao`, `AuditReceiptSigner`, `DefaultAuditKeyProvider`, `AuditEventEntity`, and hash chain verification).

### Security Guardrails
- **Immutable Forbidden Intents**: Removing or bypassing any intent in `PolicyEngine.FORBIDDEN_INTENTS` is strictly prohibited and will result in immediate rejection of the PR.
- **Zero Cloud Egress**: Introducing any network client (Retrofit, Ktor, OkHttp, Volley) or telemetry SDK outside local Room/DataStore persistence will fail CI and be rejected.
- **Cryptographic Rigor**: Custom hashing or weak cryptography is disallowed. Passwords and PINs must utilize PBKDF2WithHmacSHA256 (10,000+ iterations with random 16-byte salt) with constant-time verification (`MessageDigest.isEqual`).

---

## Code Quality & Testing Standards

- **Unit Testing**: All business logic, intent matching, policy rules, and cryptographic helpers must have comprehensive unit tests.
- **Thread Safety**: Never invoke Room DAO calls or disk operations on the Android Main thread. Always wrap with `withContext(ioDispatcher)`.
- **UI State & Accessibility**: Compose screens must hoist state to ViewModels, provide stable keys for lazy collections, and follow Material 3 design and Android accessibility guidelines.
- **Data Redaction**: Sensitive personal data (phone numbers, emails, tokens) must always be masked using `Redactor` before logging or persisting debug information.
