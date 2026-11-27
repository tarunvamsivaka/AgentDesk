# AgentDesk Multi-Device Zero-Knowledge Sync Specification

> **Status:** Final Architectural Specification (Phase 5)  
> **Classification:** Optional Extension Architecture (Isolated from Offline Base Build)  
> **Security Model:** Zero-Knowledge End-to-End Encrypted (E2EE) with Deterministic Merkle CRDTs

---

## 1. Executive Architectural Principle & Base Isolation Invariant

AgentDesk's founding premise is **absolute privacy and zero cloud egress**. Under no circumstances will network connectivity, cloud telemetry, or remote synchronization be introduced into the base application.

### 1.1 The Strict Build Separation Invariant

```
┌────────────────────────────────────────────────────────┐
│           AgentDesk Base Distribution (Default)        │
│  - Exactly 0 network permissions                       │
│  - android.permission.INTERNET is STRICTLY EXCLUDED     │
│  - Pure local processing & local storage only           │
│  - Formally verified by ZeroCloudEgressVerificationTest │
└────────────────────────────────────────────────────────┘
                           ▲
                           │ Separated at source & build configuration
                           ▼
┌────────────────────────────────────────────────────────┐
│           AgentDesk Multi-Device Sync Flavor (Opt-In)  │
│  - Separate Gradle build flavor / isolated variant     │
│  - Separate package identity (com.agentdesk.sync)      │
│  - Independent source set (:feature:sync-e2ee)         │
│  - User must explicitly choose to install this flavor  │
└────────────────────────────────────────────────────────┘
```

1. **Base Distribution Purity**: The primary APK/AAB distribution on app stores and GitHub releases is compiled without `:feature:sync-e2ee` and contains **zero** network permissions (`android.permission.INTERNET`).
2. **Opt-In Sync Flavor**: Multi-device synchronization is implemented as a specialized build flavor or separate companion module. It requires explicit user activation and generates a distinct APK artifact with a distinct cryptographic signature profile.
3. **Zero Knowledge on Relays**: Any sync server or intermediary relay operates solely as an encrypted blind mailbox. The relay possesses zero decryption keys, zero user identifiers, and zero document plaintext.

---

## 2. Cryptographic Protocol & Key Architecture

The synchronization protocol relies on authenticated end-to-end encryption with perfect forward secrecy and out-of-band device enrollment.

```
Device A (Enrolled)                                       Device B (New)
        │                                                         │
        │ 1. Generate Ephemeral ECDH (X25519)                     │
        │    Display Air-Gapped Setup QR:                         │
        │    { ephemeral_pubkey_A, pairing_token, auth_nonce }     │
        │                                                         │
        │                  [ Air-Gapped QR Scan ]                 │
        │ ──────────────────────────────────────────────────────> │
        │                                                         │ 2. Generate Ephemeral ECDH (X25519)
        │                                                         │    Compute Shared Secret:
        │                                                         │    SS = X25519(priv_B, pub_A)
        │                                                         │    Derive SessionKey = HKDF(SS, pairing_token)
        │                                                         │
        │ 3. Local Wi-Fi Direct / BLE Handshake                   │
        │ <────────────────────────────────────────────────────── │ Send encrypted enrollment request
        │                                                         │
        │ 4. Verify user biometric / PIN on Device A              │
        │    Export Root Sync Key encrypted with SessionKey       │
        │ ──────────────────────────────────────────────────────> │
        │                                                         │ 5. Store Root Sync Key in AndroidKeyStore
        │                                                         │    Device enrollment complete
```

### 2.1 Key Hierarchy

| Key Identifier | Algorithm | Storage Location | Purpose |
| :--- | :--- | :--- | :--- |
| **Root Sync Key ($K_{\text{root}}$)** | 256-bit symmetric (`AES-256-GCM`) | `AndroidKeyStore` (Hardware-backed StrongBox / TEE) | Master encryption key for the user's sync replica ring. Never leaves device memory unencrypted. |
| **Device Signing Key Pair ($K_{\text{sig}}$)** | Ed25519 | `AndroidKeyStore` | Authenticates sync mutations and tombstones originated by this device. |
| **Document Content Key ($K_{\text{doc}}$)** | 256-bit symmetric (`AES-256-GCM`) | Derived per collection via HKDF-SHA256 | Encrypts note, knowledge, and task payloads. |
| **Blind Blind-Index Token ($T_{\text{blind}}$)** | HMAC-SHA256 | Derived per record | Blind token enabling idempotent conflict detection without exposing entity IDs. |

### 2.2 Pairing & Device Enrollment

1. **Air-Gapped Optical Handshake**: New device pairing begins by displaying a high-density QR code on the primary enrolled device containing:
   - Device A Ephemeral X25519 Public Key ($PK_A$)
   - Cryptographic pairing token (128-bit CSPRNG nonce)
   - Visual SAS (Short Authentication String) for human comparison (e.g. 6-digit confirmation code)
2. **Local Direct Transport**: The secondary device scans the QR code and establishes a direct peer-to-peer connection over local Wi-Fi Direct or Bluetooth Low Energy (BLE). No internet connectivity is utilized during pairing.
3. **Zero-Knowledge Handshake**: Devices perform an X25519 ECDH exchange with HKDF-SHA256 key derivation. Device A prompts for biometric authentication before transmitting the encrypted Root Sync Key ($K_{\text{root}}$) over the local channel.
4. **Device Ring Registry**: Every active device is registered in a signed `DeviceRingManifest` signed by the user's root signing authority. Devices can be revoked instantly by publishing a signed revocation tombstone.

---

## 3. Data Model & Conflict-Free Replication (CRDT)

Synchronization operates over a state-based Conflict-Free Replicated Data Type (CRDT) backed by Merkle trees to minimize bandwidth and guarantee eventual consistency.

### 3.1 Sync Record Envelope

All synchronized mutations are wrapped in a zero-knowledge envelope before transmission:

```json
{
  "sync_version": 1,
  "ring_id": "urn:agentdesk:ring:8f2a1b9c...",
  "record_id_blind": "hmac_sha256(K_blind, original_id)",
  "vector_clock": {
    "dev_pixel8_01": 142,
    "dev_tab_02": 89
  },
  "timestamp_epoch_ms": 1773829200000,
  "schema_type": "NOTE | TASK | KNOWLEDGE_CHUNK | CUSTOM_RULE",
  "operation": "UPSERT | TOMBSTONE",
  "nonce": "base64_12_byte_iv",
  "encrypted_payload": "base64_ciphertext_aes_256_gcm",
  "auth_tag": "base64_16_byte_tag",
  "signature_ed25519": "base64_signature_of_envelope"
}
```

### 3.2 Conflict Resolution Strategy

- **Notes & Knowledge Chunks**: State-based LWW-Element-Set (Last-Write-Wins with deterministic tie-breaking based on lexicographical device fingerprint order).
- **Tasks & Checklists**: Observed-Remove Set (OR-Set) CRDT ensuring tasks added concurrently are preserved and completion status converges deterministically.
- **Custom Rules & Policy Overrides**: Strict user-confirmation merge policy. Concurrent rule modifications generate a local conflict badge requiring manual user selection in the Settings Screen.
- **Tombstones & Deletion Pruning**: Deletions are propagated as cryptographically signed tombstones. Tombstones are retained for 30 days before being garbage collected from the local Merkle index.

---

## 4. Blind Relay Transport Architecture

When devices are not on the same local network, synchronization may optionally use a blind storage relay (e.g., self-hosted MinIO, AWS S3, Cloudflare R2, or custom relay).

```
Device A (Local LAN)               Blind Storage Relay               Device B (Remote)
         │                                  │                                │
         │ Encrypt mutation with K_doc      │                                │
         │ Upload ciphertext blob:          │                                │
         │ PUT /v1/sync/{ring_id}/{hash}    │                                │
         │ ───────────────────────────────> │                                │
         │                                  │ Store opaque blob              │
         │                                  │                                │
         │                                  │ Polled / long-polled by B:     │
         │                                  │ GET /v1/sync/{ring_id}/changes │
         │                                  │ ─────────────────────────────> │
         │                                  │                                │ Verify Ed25519 sig
         │                                  │                                │ Decrypt with K_doc
         │                                  │                                │ Ingest into local Room DB
```

### 4.1 Relay Security Invariants

1. **Zero Access to Keys**: The relay never receives $K_{\text{root}}$, $K_{\text{doc}}$, or any user credentials.
2. **Opaque Identifiers**: Record IDs and collection names are hashed using salted HMACs ($T_{\text{blind}}$) preventing traffic analysis or metadata profiling.
3. **No Metadata Leakage**: Payload lengths are padded with random dummy bytes up to standard 4 KiB block boundaries to defeat size-correlation attacks.
4. **Relay Independence**: Users can configure any self-hosted S3-compatible bucket, Nextcloud instance, or local WebDAV server. No proprietary hosted lock-in exists.

---

## 5. Security & Invariant Checklist

- [x] **Base Build Isolation**: Core application modules (`:app`, `:agent`, `:tools`, `:core:*`) contain zero references to sync transport or network APIs.
- [x] **Zero Telemetry**: Sync protocol contains zero analytics, telemetry beacons, or reporting calls.
- [x] **Device Revocation**: Lost or stolen devices can be severed immediately from any enrolled device by publishing a root-signed key rotation event.
- [x] **Tamper Evidence**: All payloads carry HMAC-SHA256 authentication tags and Ed25519 device signatures; corrupted or tampered blobs are dropped with audit logging.
- [x] **Audit Logging**: Every sync pull and push is recorded in `AuditDao` with timestamp, blind record ID, and cryptographic verification status.
