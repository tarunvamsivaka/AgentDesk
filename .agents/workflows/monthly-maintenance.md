# Workflow: Monthly Maintenance

Handles routine security scans, dependency updates, CVE audits, and dead code cleanup.

## Steps

1. **Dependency Audit**:
   - Inspect dependency versions against Gradle version catalog (`gradle/libs.versions.toml`).
   - Run dependency tree check:
     ```bash
     ./gradlew -q dependencies --configuration debugRuntimeClasspath
     ```
   - Check for known CVEs or license incompatibilities (ensure zero-network, local-only FOSS compatibility).

2. **Dead Code & Hygiene**:
   - Inspect R8 / Proguard mapping and unused dependencies.
   - Remove unused resources, obsolete imports, and dead test fixtures.

3. **Constitution & Security Integrity**:
   - Run `tools/verify-constitution.ps1`.
   - Run `ZeroCloudEgressVerificationTest` to verify zero network regressions.

4. **Document Findings**:
   - Record updates in `docs/PROGRESS_LEDGER.md`.
