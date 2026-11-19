---
trigger: always_on
description: Android and Kotlin Engineering Standards for AgentDesk.
---

# SECTION 3: ANDROID & KOTLIN STANDARDS

1. **Stack & UI Standards**:
   - Kotlin 2.0.0, Jetpack Compose Material 3 Adaptive.
   - Hilt for dependency injection across all modules.
   - Coroutines with `StateFlow` and `collectAsStateWithLifecycle()` in the UI layer.
   - Strict adherence to structured concurrency, explicit cancellation, and no `GlobalScope`.

2. **Persistence & Data Safety**:
   - Room with explicit, versioned migrations only (`MIGRATION_X_Y`).
   - `fallbackToDestructiveMigration()` is strictly banned in production builds.
   - Ensure all schema changes have accompanying schema JSON export and migration unit tests.

3. **Test-Driven Development (TDD)**:
   - Strict red-green-refactor loop: write a failing unit or instrumentation test that reproduces each bug or asserts requirement behavior before writing the fix.
   - Never weaken assertions, delete tests, or mock out the system under test to achieve a green build.

4. **Git & Verification Workflow**:
   - One feature branch per phase (`phase-1/security-and-signing`, etc.).
   - One atomic commit per ticket (`type(scope): description`).
   - Run `./gradlew --no-daemon lintDebug testDebugUnitTest` after every ticket.
