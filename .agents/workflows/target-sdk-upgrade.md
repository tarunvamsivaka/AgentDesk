# Workflow: Target SDK Upgrade

Guides upgrading `targetSdk` / `compileSdk` to new Android API levels while ensuring zero permission and behavior regressions.

## Steps

1. **Review Platform Changes**:
   - Inspect Android behavioral changes for the new target SDK level (e.g., Android 15/16 foreground service types, photo picker, edge-to-edge enforcement).

2. **Update Gradle Configuration**:
   - Update `compileSdk` and `targetSdk` in `build.gradle.kts` modules.
   - Run build:
     ```bash
     ./gradlew --no-daemon assembleDebug
     ```

3. **Audit Manifest & Permissions**:
   - Dump merged manifest:
     ```bash
     aapt2 dump permissions app/build/outputs/apk/debug/app-debug.apk
     ```
   - Ensure zero forbidden permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `PACKAGE_USAGE_STATS`, `USE_FINGERPRINT`).

4. **Run Regression Suites**:
   - Execute all unit and tiered E2E tests:
     ```bash
     ./gradlew testDebugUnitTest
     ```
   - Run release gate verification:
     ```bash
     ./scripts/verify_release_gate.sh
     ```
