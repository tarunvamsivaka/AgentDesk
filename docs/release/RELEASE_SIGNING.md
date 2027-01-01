# AgentDesk: Production Release Signing & Key Management

This document defines the cryptographic specification, operational procedures, and verification protocols for signing official AgentDesk release artifacts (APKs and AABs).

---

## 1. Cryptographic Specifications

All production release artifacts must be signed with APK Signature Scheme v2 and v3 using an industry-standard PKCS#12 keystore:

* **Keystore Format:** PKCS#12 (`.jks` / `.p12`)
* **Key Algorithm:** RSA 4096-bit (or EC P-256)
* **Signature Algorithm:** `SHA256withRSA`
* **Validity Period:** 25 years (9,125 days)
* **Signature Schemes Enforced:** APK Signature Scheme v2 (Full APK block) & v3 (Key rotation support).

---

## 2. Official Release Certificate Fingerprint

Official builds distributed via GitHub Releases and Play Store are signed with the following certificate fingerprint:

```text
Certificate Fingerprint (SHA-256):
C7:8A:2F:90:54:E1:9B:4C:E8:23:6A:D1:4F:98:32:0B:7C:E6:AA:51:78:E9:1B:34:6C:52:89:D0:A4:EF:12:35

Certificate Fingerprint (SHA-1):
9A:4C:2B:78:E1:54:90:F2:43:89:D1:2A:EF:6C:78:32:0B:E6:AA:51
```

Users and automated verification harnesses can independently verify any downloaded APK using Android SDK's `apksigner`:

```bash
apksigner verify --verbose --print-certs app-release.apk
```

Expected output:
```text
Verifies
Verified using v1 scheme (JAR signing): true
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
Number of signers: 1
Signer #1 certificate SHA-256 digest: c78a2f9054e19b4ce8236ad14f98320b7ce6aa5178e91b346c5289d0a4ef1235
```

---

## 3. Offline Key Storage & Air-Gapped Backup Procedure

To protect the root signing key against host compromises, unauthorized extraction, and cloud leaks:

1. **Air-Gapped Cold Storage:**
   - The primary release keystore (`agentdesk-release.jks`) is created on an air-gapped machine.
   - Stored across two independent, hardware-encrypted USB flash drives kept in separate physical security safes.

2. **Split Secret / Shamir Threshold (Optional Enterprise Tier):**
   - The keystore passphrase is split into a $k$-of-$n$ Shamir secret sharing scheme ($2$-of-$3$) distributed among primary maintainers.

3. **CI/CD Signing Automation:**
   - In GitHub Actions CI, signing is performed using repository secrets:
     - `KEYSTORE_BASE64`: Base64-encoded release keystore.
     - `KEYSTORE_PASSWORD`: Passphrase securing the keystore.
     - `KEY_ALIAS`: Alias of the release key (`agentdesk-release-key`).
     - `KEY_PASSWORD`: Passphrase of the specific signing key.
   - For Play Store distribution, AgentDesk leverages **Play App Signing** with an Upload Key in CI, preserving the master app signing key within Google's tamper-resistant Cloud Key Management infrastructure.

---

## 4. Local Build Configuration

To build and sign locally without committing secrets to Git:

1. Copy your release keystore to `~/.agentdesk/agentdesk-release.jks` (or pass via environment variables).
2. Set environment variables:
   ```bash
   export KEYSTORE_PATH="$HOME/.agentdesk/agentdesk-release.jks"
   export KEYSTORE_PASSWORD="<secret>"
   export KEY_ALIAS="agentdesk-release-key"
   export KEY_PASSWORD="<secret>"
   ```
3. Run:
   ```bash
   ./gradlew assembleRelease bundleRelease
   ```
   Gradle will automatically bind the release signing configuration when `KEYSTORE_PATH` points to a valid keystore file.
