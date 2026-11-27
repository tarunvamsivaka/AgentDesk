---
trigger: always_on
description: Architectural Non-Negotiables for AgentDesk.
---

# SECTION 2: AGENTDESK ARCHITECTURAL NON-NEGOTIABLES

1. **Zero cloud egress.** `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` must never appear in the merged release manifest.
2. **No stubs posing as production.** Never mark an AI provider, embedding model, database encryption layer, or tool complete if it relies on hardcoded keywords (`"John"`, `"Mom"`), `String.hashCode()`, or unencrypted SQLite. Label every fallback tier honestly in code and in the UI.
3. **No hardcoded secrets in production.** No HMAC keys, passphrases, or salts in `src/main`. Test signers such as `DefaultAuditReceiptSigner` belong only in `src/test` or `testFixtures`.
4. **Universal AppLock enforcement.** Every exported component must enforce `AppLockManager` when AppLock is enabled. At minimum that means `MainActivity`, `AssistantOverlayActivity`, and `ShareReceiverActivity`. Run a manifest audit in Phase 1 to find any other exported component and bring it under the same rule.
5. **Truth in documentation.** Do not write version numbers or SHA-256 checksums into `docs/PROGRESS_LEDGER.md`, `README.md`, or release notes until `./scripts/verify_release_gate.sh` exits `0` on the actual compiled binary.
6. **Large models are never bundled.** On-device LLM, embedding, and speech model files are sideloaded by the user through a Storage Access Framework picker and verified by SHA-256 before use. They never go into the APK or AAB. The base-module size limit in Phase 4 applies only to code and assets that ship inside the bundle.
7. **Honest tier labeling.** The UI shows the execution tier that actually ran (`Tier 0`, `Tier 1`, or `Tier 2`). A tier that is unavailable on the device is shown as unavailable, never silently replaced.
