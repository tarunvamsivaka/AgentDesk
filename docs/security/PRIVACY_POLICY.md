# AgentDesk Production Privacy Policy

> **Effective Date:** November 15, 2026  
> **Version:** 1.0.0-PROD  
> **Application Package:** `com.agentdesk`  
> **Publisher / Developer:** AgentDesk Open Source Project  
> **Contact / Privacy Officer:** `privacy@agentdesk.local` | `security@agentdesk.local`  

---

## 1. Introduction & Our Core Privacy Commitment

Welcome to **AgentDesk**. AgentDesk is an adaptive, privacy-first, on-device AI copilot designed for Android. 

Most conventional AI assistants operate by transmitting your voice, documents, contacts, calendar entries, and chat logs to remote cloud servers for analysis, profiling, and server-side machine learning. **AgentDesk fundamentally rejects this surveillance model.**

AgentDesk is architected around a non-negotiable principle: **Zero Cloud Egress**. 
* The application contains **zero network permissions** (`android.permission.INTERNET` is permanently excluded).
* We have **no cloud servers, no user accounts, no remote databases, and no telemetry services**.
* All language modeling, intent routing, full-text document indexing, semantic vector calculations, and habit modeling execute **100% locally on your device's physical hardware**.
* Your personal information, files, voice input, and conversations **never leave your physical device**.

This Privacy Policy explains how AgentDesk processes your information locally on your device, how your data is secured, and how you exercise your legal rights under global data protection laws, including:
* **The European Union & UK General Data Protection Regulation (GDPR / UK GDPR)**
* **India's Digital Personal Data Protection Act, 2023 (DPDP Act 2023)**
* **The California Consumer Privacy Act, as amended by the California Privacy Rights Act (CCPA / CPRA)**
* Other regional privacy frameworks (including Brazil's LGPD, Canada's PIPEDA, and Australia's Privacy Act).

---

## 2. Information We Process (and Do NOT Collect)

Because AgentDesk does not transmit data across the internet, we do not "collect," "receive," or "store" your data on remote systems. Instead, data processing is strictly local to your Android operating system sandbox.

### 2.1 Information Processed Locally on Your Device

| Category of Data | What is Processed Locally | How It Is Processed & Stored | Retention & Disposal |
|---|---|---|---|
| **Chat Conversations & Prompts** | Text queries and prompts you submit to the on-device AI model. | Stored within your sandboxed SQLite/Room database (`chat_message` table). Pre-redacted via `Redactor`. | Retained until you clear chat history or delete all local data. |
| **Imported Files & Documents** | Documents you explicitly choose to index (.txt, .md, .docx, .pdf) via Android's Storage Access Framework (SAF). | Parsed on-device, partitioned into semantic text chunks, and stored as quantized vector embeddings in local Room tables (`text_chunk`). | Retained until you remove the document in the Library or wipe local data. |
| **Voice Dictation (Audio)** | Spoken voice input when you activate offline speech-to-text. | Captured via microphone (`RECORD_AUDIO`), converted to text in-memory using on-device STT engines. Audio buffers are **ephemeral in RAM** and discarded immediately upon transcription. | **Never stored to disk; never transmitted.** Discarded immediately. |
| **Contacts & Phone Numbers** | Contact names and telephone numbers. | When you ask to call or text a person, `ContactResolver` queries your local device address book (`READ_CONTACTS`) to resolve their number and prefill the system dialer or SMS intent. | **Never copied or stored in our database.** Lookups occur dynamically on-demand. |
| **Device Calendar** | Calendar events, meeting times, and agendas. | When requested, reads your local device calendar (`READ_CALENDAR`) to summarize upcoming events or writes events (`WRITE_CALENDAR`) directly or via system intent. | Calendar events remain in your native Android calendar provider. |
| **Alarms & Timers** | Alarm labels, hours, minutes, and timer durations. | Instructs Android's native Alarm Clock (`com.android.alarm.permission.SET_ALARM`) to schedule alarms and countdowns. | Handled by your device's native clock application. |
| **App Usage & Routine Stats** | Frequencies of app actions and routine triggers. | When usage access is granted, local habit counters are maintained in `user_habit_stats` to suggest relevant local actions. | Stored strictly in local Room DB; deleted upon user data wipe. |
| **Device Hardware Metrics** | Battery level, charging state, thermal status, available RAM, and internal storage space. | Queried via Android's public `BatteryManager`, `PowerManager`, `ActivityManager`, and `StatFs` APIs. Used by `ResourceGovernor` to throttle heavy AI tasks when battery is low or device is hot. | In-memory only; latest hardware tier cached locally. |
| **Audit Logs & Policy Receipts** | Records of tool execution requests, parameter digests, and policy decisions (`ALLOW`, `CONFIRM`, `REJECT`). | HMAC-SHA256 digitally signed receipts saved in local Room DB (`audit_event`, `policy_decision`). | Stored locally for your security review. Exportable via SAF. |

### 2.2 Information We Never Collect or Access (Architecturally Forbidden)

Under our strict architecture guidelines (`docs/NON_NEGOTIABLE_CONSTRAINTS.md`), the following operations and permissions are **hardcoded as forbidden** and cannot be executed by the AI model:
* **No Background SMS Reading:** The app does not request or possess `READ_SMS` or `RECEIVE_SMS`.
* **No Silent Communications:** The app cannot send SMS (`SEND_SMS`) or make calls (`CALL_PHONE`) silently in the background. All communications open the native Android system UI (`smsto:`, `tel:`), requiring you to manually tap Send or Call.
* **No Call Log Scraping:** The app does not request `READ_CALL_LOG`.
* **No Background Location Tracking:** The app does not request `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, or `ACCESS_BACKGROUND_LOCATION`.
* **No Accessibility Scraping:** The app does not register or run an Android Accessibility Service (`BIND_ACCESSIBILITY_SERVICE`) to spy on other apps.
* **No Silent App Installs/Deletions:** The app cannot install or delete applications in the background.
* **No Advertising Identifiers:** The app does not read or query the Google Advertising ID (GAID) or Android ID.

---

## 3. How We Use Your Information

Every operation performed by AgentDesk is executed strictly in service of fulfilling your direct on-device requests:
1. **Executing Copilot Commands:** Parsing your natural language queries using deterministic rule engines and on-device Small Language Models (Google AICore / ML Kit Prompt API or local quantized ONNX/LiteRT engines) to answer questions, take notes, or configure reminders.
2. **Local Knowledge Retrieval (RAG):** Searching your indexed notes and documents using local Full-Text Search (SQLite FTS5) and Reciprocal Rank Fusion (RRF) vector search to provide grounded answers without cloud dependencies.
3. **Safety & Policy Verification:** Evaluating every requested action against `PolicyEngine` to protect you against adversarial prompt injections and ensure sensitive actions require explicit human confirmation.
4. **Hardware Resource Governance:** Regulating memory and processor workloads based on real-time battery and thermal diagnostics to ensure the app never causes device overheating or unexpected battery drain.

---

## 4. Technical Security & Cryptographic Safeguards

Although your data never leaves your device, we enforce defense-in-depth security to protect your data against unauthorized physical or on-device access:

### 4.1 On-Device Encryption & Secret Derivation
* **App Lock Protection:** Your master passcode or PIN is hashed using PBKDF2 (`PBKDF2WithHmacSHA256`) with **100,000 iterations** and a 16-byte cryptographically secure random salt (`SecureRandom`). Passcode verification is conducted using constant-time comparison (`MessageDigest.isEqual`) to eliminate timing side-channel attacks.
* **Encrypted Offline Vaults (`.agentdesk`):** When you export your data vault, all files, notes, embeddings, and audit trails are encrypted into a single archive using **AES-256-GCM** authenticated encryption with **600,000 PBKDF2 iterations** and HMAC-SHA256 integrity verification. Cipher modes lacking authentication (such as ECB or CBC) are programmatically rejected.
* **Biometric Authentication:** Biometric access utilizes Android's hardware-backed `BiometricPrompt` (`androidx.biometric.BiometricPrompt`), backed by the device's Secure Element (SE) / StrongBox KeyStore.
* **Screen Scraping & Screenshot Prevention:** Sensitive views (including Lock Screen, PIN entry, and Vault dialogs) enforce `WindowManager.LayoutParams.FLAG_SECURE` (`SecureWindowProtection`) to block Android OS screenshots, third-party screen recorders, and task-switcher thumbnail caching.

### 4.2 Pre-Persistence PII Redaction
Prior to storing command history in the local database, inputs are evaluated by `Redactor`. Phone numbers, email addresses, credit card numbers, and authorization tokens/passwords are stripped and replaced with generic tokens (`[REDACTED_PHONE]`, `[REDACTED_EMAIL]`, `[REDACTED_CARD]`, `[REDACTED_TOKEN]`), preventing accidental leakage of sensitive identifiers.

### 4.3 Total Cloud Backup Exclusion
To prevent cloud providers from silently extracting your data during automated Android backups, AgentDesk explicitly disables OS backups:
* `android:allowBackup="false"` in the application manifest.
* `@xml/data_extraction_rules` explicitly excludes root internal storage, Room databases, and SharedPreferences from cloud backup and automated device-to-device transfer.
* `@xml/backup_rules` excludes all internal and external database paths from legacy Android backup agents.

---

## 5. Compliance with Global Data Protection Regulations

### 5.1 European Union & UK General Data Protection Regulation (GDPR)

Under the GDPR (Regulation (EU) 2016/679) and the UK Data Protection Act 2018:
* **Data Controller vs. Processor:** You, the user, retain complete and exclusive ownership and control of your personal data. The AgentDesk application operates as a purely local software tool running under your direct custody. The developers of AgentDesk do not act as a Data Controller or Data Processor because we have zero access, custody, or possession of your data.
* **Legal Basis for Processing:** Local processing of your data is based on:
  * *Article 6(1)(b) (Performance of a Contract):* Processing necessary to deliver the features of the offline copilot that you request.
  * *Article 6(1)(a) (Consent):* Specific Android runtime permissions (e.g., Contacts, Calendar, Microphone) which you grant or revoke at will.
* **Your GDPR Rights and How AgentDesk Fulfills Them:**
  * **Right of Access (Article 15):** You have immediate, direct access to view all stored conversations, notes, indexed documents, and audit logs within the app interface at any time.
  * **Right to Rectification (Article 16):** You can directly edit or update your notes, custom rules, and settings in the app.
  * **Right to Erasure / Right to be Forgotten (Article 17):** You can permanently erase all local data in a single tap via **Settings &rarr; Storage & Privacy &rarr; Delete All Local Data**. Furthermore, clearing app storage in Android Settings or uninstalling the app permanently erases the SQLite database and all encryption keys.
  * **Right to Restriction of Processing (Article 18):** You can revoke any permission (Contacts, Calendar, Microphone) at any time in Android Settings, restricting local processing immediately.
  * **Right to Data Portability (Article 20):** You can export your data at any time via standard, machine-readable formats:
    * Audit trail export in JSON or plain text format (`AuditViewModel.exportAuditHistory`).
    * Full offline database backup in encrypted `.agentdesk` vault format (`VaultManager.encryptVaultStream`).
  * **Right to Object (Article 21):** You have complete autonomy to disable features, delete custom rules, or cease application usage without impedance.
  * **Automated Individual Decision-Making & Profiling (Article 22):** AgentDesk does not make legal-effect decisions about you based on automated profiling. Sensitive operations (communication intents, calendar event creation) are gated by `PolicyEngine` and require mandatory Human-in-the-Loop (HITL) manual confirmation.
* **International Data Transfers:** Because AgentDesk has zero network egress, **no personal data is ever transferred across international borders**.

### 5.2 India's Digital Personal Data Protection Act, 2023 (DPDP Act 2023)

Under the DPDP Act 2023:
* **Data Principal & Data Fiduciary:** You are the **Data Principal**. Because AgentDesk functions entirely offline without server infrastructure, the software developers do not act as an external **Data Fiduciary**. You exercise sole and sovereign control over your digital personal data residing on your mobile device.
* **Notice & Consent (Sections 5 & 6):** 
  * Explicit, itemized notice is provided whenever a runtime permission is requested.
  * Consent is granular, freely given, and can be withdrawn at any time through Android System Settings without affecting core offline functionality.
* **Rights of the Data Principal (Sections 11–14):**
  * **Right to Access Information (Section 11):** Complete transparency into all local data processing via the built-in Audit Trail and Local Diagnostics screen.
  * **Right to Correction & Erasure (Section 12):** Immediate, permanent erasure of personal data via the in-app `Delete All Local Data` function.
  * **Right of Grievance Redressal (Section 13):** If you have any privacy questions or concerns, you can contact our designated Privacy Officer at `privacy@agentdesk.local`. Inquiries are acknowledged within 48 hours.
  * **Right to Nominate (Section 14):** You can delegate custody of your device and offline encrypted backups to a nominee in accordance with your estate or personal planning preferences.
* **Protection of Children's Personal Data (Section 9):** AgentDesk does not engage in behavioral monitoring, targeted tracking, or profiling of children.

### 5.3 California Consumer Privacy Act & CPRA (CCPA / CPRA)

Under the California Consumer Privacy Act (California Civil Code § 1798.100 et seq.):
* **We Do NOT Sell or Share Your Personal Information:** AgentDesk does not sell, rent, release, disclose, disseminate, make available, transfer, or otherwise communicate personal information to another business or third party for monetary or other valuable consideration. We do not share personal information for cross-context behavioral advertising.
* **Categories of Personal Information Processed:**
  * Identifiers (names, phone numbers, email addresses): Processed locally in RAM solely for user-initiated communications prefill; redacted from disk logs.
  * Commercial Information: Not collected.
  * Biometric Information: Processed strictly by Android OS Keystore / BiometricPrompt for app unlock; raw biometrics are never accessible to AgentDesk.
  * Internet or Network Activity: Not collected. No internet access.
  * Geolocation Data: Not collected.
  * Audio / Voice Information: Processed ephemerally in RAM for speech-to-text; immediately discarded.
* **Consumer Rights Under CCPA/CPRA:**
  * **Right to Know / Access:** Direct access to all stored information within the application.
  * **Right to Delete:** One-tap complete deletion within the app or via standard Android uninstallation.
  * **Right to Correct:** In-app editing tools for notes, custom rules, and configurations.
  * **Right to Opt-Out of Sale/Sharing:** Because we do not sell or share data, opt-out mechanisms are unnecessary; privacy is enforced by default.
  * **Right to Limit Use of Sensitive Personal Information:** Sensitive data processing is restricted strictly to necessary on-device operations you direct.
  * **Right to Non-Discrimination:** All users receive full functionality without degradation or penalty regardless of how they exercise their privacy rights.

---

## 6. Third-Party Libraries and External Links

* **Zero Third-Party Tracking SDKs:** AgentDesk contains no advertising SDKs, tracking pixels, or third-party telemetry tools.
* **System Intents to Native Apps:** When you request an action involving an external app (such as placing a phone call, sending an SMS, or opening a web link), AgentDesk creates a standard Android Intent (`tel:`, `smsto:`, `https:`). Once you choose to launch that system app, the privacy policy and terms of service of that specific third-party application or service govern your interactions with them.

---

## 7. Children's Privacy (COPPA & Global Standards)

AgentDesk is a general-purpose productivity assistant and is not directed at children under the age of 13 (or under 16/18 where applicable by local law). Because the app collects no personal data and has no network capabilities, it does not knowingly collect, store, or transmit personal data from children.

---

## 8. Data Retention, Portability & Deletion Guide

You have complete, unmediated control over your data lifecycle:

### How to Export Your Data (Data Portability)
1. **Audit Trail Export:** Go to **Settings &rarr; Audit & Security &rarr; Export Audit Trail**. Choose JSON or Plain Text format. Select a local folder or external drive using Android's Storage Access Framework.
2. **Encrypted Vault Export:** Go to **Settings &rarr; Storage & Privacy &rarr; Export Vault**. Set a strong passphrase. AgentDesk encrypts all notes, documents, and settings into an authenticated `.agentdesk` file.

### How to Completely Delete Your Data (Right to Erasure)
1. **In-App Atomic Deletion:** Go to **Settings &rarr; Storage & Privacy &rarr; Delete All Data** and tap **Delete All Local Data**. Confirm the prompt. All database tables, cached files, embeddings, and logs are atomically wiped.
2. **Android System Erasure:** Go to Android **Settings &rarr; Apps &rarr; AgentDesk &rarr; Storage & Cache &rarr; Clear Storage**. This instantly wipes all local databases and settings.
3. **Application Uninstallation:** Uninstalling AgentDesk removes the application sandbox, permanently and unrecoverably deleting all internal files and encryption keys.

---

## 9. Changes to this Privacy Policy

We may update this Privacy Policy from time to time to reflect code improvements, new features, or evolving legal requirements. Because we have no email addresses or network channels to notify you remotely, policy updates will be:
1. Documented in the project repository (`docs/PRIVACY_POLICY.md`).
2. Included in application release notes and displayed inside the app under **Settings &rarr; About & Privacy Policy**.
3. Reflected in the "Effective Date" at the top of this document.

Continued use of AgentDesk after any modification constitutes acceptance of the updated policy.

---

## 10. Contact Us & Grievance Redressal

If you have questions, comments, or concerns regarding this Privacy Policy, or if you wish to submit a security or privacy inquiry, please contact our team:

* **Email:** `privacy@agentdesk.local`
* **Security & Vulnerability Reports:** `security@agentdesk.local`
* **Repository & Issue Tracking:** Submit an inquiry via GitHub Private Vulnerability Reporting or repository issues under label `compliance`.

Our privacy and engineering teams are committed to responding to all formal privacy and compliance inquiries within **48 hours**.
