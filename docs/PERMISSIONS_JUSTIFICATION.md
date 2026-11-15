# AgentDesk Permissions Justification & Offline Degradation Specification

> **Target Platform:** Android 10 (API 29) through Android 16 (API 36)  
> **Application Package:** `com.agentdesk`  
> **Standard:** Google Play Permissions & User Data Policy Compliance  
> **Core Principle:** Minimal Privileges, Transparent System UI, and Graceful Offline Degradation  

---

## 1. Permission Architecture Overview

AgentDesk adheres to a strict principle of **least privilege**. Permissions are requested solely to deliver concrete, user-initiated features. 

Key architectural guardrails:
1. **Zero Network Permissions:** `android.permission.INTERNET` is **never declared**. The application cannot make network requests under any circumstance.
2. **Transparent System UI for Sensitive Actions:** For communications (SMS, phone calls) and alarm scheduling, AgentDesk utilizes Android's native system Intents (`smsto:`, `tel:`, `AlarmClock.ACTION_SET_ALARM`). Silent background execution is permanently blocked by `PolicyEngine.FORBIDDEN_INTENTS`.
3. **Storage Access Framework (SAF) Instead of Broad Storage Permissions:** The app **never requests** `READ_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE`, or `MANAGE_EXTERNAL_STORAGE`. All file imports and exports occur via Android's scoped document picker.
4. **Graceful Offline Degradation:** If the user denies or revokes any optional permission, AgentDesk never crashes or terminates; instead, it falls back to functional alternative workflows (such as launching system intents or prompting for manual text input).

---

## 2. Complete Permissions Inventory & Justifications

The table below outlines every permission declared in `app/src/main/AndroidManifest.xml`:

| Android Permission | Protection Level | Declaring Component / Tool | Primary User-Facing Purpose |
|---|---|---|---|
| `android.permission.READ_CONTACTS` | Dangerous (Runtime) | `ContactResolver`, `CommunicationTool` | Resolving contact names to telephone numbers when the user directs the copilot to call or message a contact. |
| `android.permission.READ_CALENDAR` | Dangerous (Runtime) | `CalendarEventTool` | Answering schedule questions (e.g. "What meetings do I have today?") and checking for calendar conflicts. |
| `android.permission.WRITE_CALENDAR` | Dangerous (Runtime) | `CalendarEventTool` | Direct insertion of events and meetings into the local device calendar upon user request. |
| `com.android.alarm.permission.SET_ALARM` | Normal (Install-Time) | `AlarmTimerTool` | Scheduling wake-up alarms and countdown timers via the device clock. |
| `android.permission.RECORD_AUDIO` | Dangerous (Runtime) | Speech Recognition Engine | Capturing offline microphone audio for hands-free voice dictation. |
| `android.permission.READ_MEDIA_AUDIO` | Dangerous (Runtime) | Share Bridge / Audio Note Player | User-initiated playback of shared local audio notes (API 33+). |
| `android.permission.POST_NOTIFICATIONS` | Dangerous (Runtime) | System Notifications | Alerting user when background document indexing completes or when multi-step tasks require confirmation (API 33+). |
| `android.permission.USE_BIOMETRIC` | Normal (Install-Time) | `AppLockManager` | Biometric authentication (fingerprint / face) for unlocking the application and accessing private vaults. |
| `android.permission.USE_FINGERPRINT` | Normal (Install-Time, Legacy) | `AppLockManager` | Legacy biometric authentication fallback for devices on Android 9/10 (API 28–29). |
| `android.permission.PACKAGE_USAGE_STATS` | Special Access (AppOps) | Ambient Habit Tracker (`HabitDao`) | Modeling ambient routines (e.g., typical app launch times) to offer contextual local suggestions. |

---

## 3. Detailed Per-Permission Specifications

---

### 3.1 `android.permission.READ_CONTACTS`

* **Manifest Declaration:** `<uses-permission android:name="android.permission.READ_CONTACTS" />`
* **Protection Level:** Runtime / Dangerous
* **Triggering Features:** `CommunicationTool` (`draft_sms`, `open_dialer`), `ContactResolver`
* **Exact Android APIs Invoked:**
  ```kotlin
  context.contentResolver.query(
      ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
      arrayOf(
          ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
          ContactsContract.CommonDataKinds.Phone.NUMBER,
          ContactsContract.CommonDataKinds.Phone.TYPE
      ),
      "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
      arrayOf("%$name%"),
      null
  )
  ```
* **User Rationale & Benefit:**  
  Allows the user to speak or type natural commands such as *"Draft an SMS to Bob saying I'm running 5 minutes late"* or *"Call Sarah"*. Without contact resolution, the user would be forced to look up and manually type raw phone numbers.
* **Privacy & Security Controls:**
  * **No Background Scraping:** Contacts are queried **only in real-time** when the user initiates a communication command naming a contact. The entire address book is never synced, copied, or stored.
  * **Pre-Persistence Redaction:** Phone numbers returned from `ContactResolver` are scrubbed by `Redactor` (`[REDACTED_PHONE]`) before any command history is persisted in Room SQLite.
  * **Direct Number Fast-Path:** If the user supplies an E.164 or numeric string (e.g., `+1-555-0199`), `ContactResolver` recognizes the numeric pattern and skips querying `ContactsContract` altogether.
* **Offline Degradation Behavior:**
  * **When Denied:** `ContactResolver.resolve()` returns `Resolution.None`.
  * **Application Response:** `CommunicationTool` catches this state and returns a helpful, actionable message:
    > *"Contacts permission is needed to look up \"Bob\". Enable it in Settings -> Apps -> AgentDesk -> Permissions, or specify the phone number directly (e.g., 'call 555-0199')."*
  * **Fallback Workflow:** The user can enter a direct phone number, or AgentDesk opens the system dialer with an empty recipient so the user can use the system contact picker directly.

---

### 3.2 `android.permission.READ_CALENDAR` & `WRITE_CALENDAR`

* **Manifest Declarations:**
  ```xml
  <uses-permission android:name="android.permission.READ_CALENDAR" />
  <uses-permission android:name="android.permission.WRITE_CALENDAR" />
  ```
* **Protection Level:** Runtime / Dangerous
* **Triggering Features:** `CalendarEventTool` (`create_calendar_event`), Schedule Summarizer
* **Exact Android APIs Invoked:**
  * Direct ContentResolver insertion:
    ```kotlin
    val values = ContentValues().apply {
        put(CalendarContract.Events.DTSTART, beginTimeMillis)
        put(CalendarContract.Events.DTEND, endTimeMillis)
        put(CalendarContract.Events.TITLE, title)
        put(CalendarContract.Events.DESCRIPTION, description)
        put(CalendarContract.Events.CALENDAR_ID, calendarId)
        put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
    }
    context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
    ```
* **User Rationale & Benefit:**  
  Enables the copilot to answer questions regarding the user's upcoming agenda (*"What meetings do I have this afternoon?"*) and create new events (*"Schedule Doctor Appointment on Friday at 10 AM"*).
* **Privacy & Security Controls:**
  * **Human-in-the-Loop Gating:** Creating calendar events is classified as `RiskLevel.MEDIUM` in `PolicyEngine`, presenting a confirmation card (`ConfirmationParameterCard`) with prefilled title, date, start time, and end time. The user must review and approve before insertion occurs.
  * **Local Provider Only:** Events are written directly into the device's local calendar provider. No remote syncing is performed by AgentDesk.
* **Offline Degradation Behavior:**
  * **Direct Intent Fallback (No Permission Required):** If `WRITE_CALENDAR` is denied or ungranted, `CalendarEventTool` automatically falls back to Android's native calendar intent:
    ```kotlin
    val intent = Intent(Intent.ACTION_INSERT).apply {
        data = CalendarContract.Events.CONTENT_URI
        putExtra(CalendarContract.Events.TITLE, title)
        putExtra(CalendarContract.Events.DESCRIPTION, description)
        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, beginTimeMillis)
        putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endTimeMillis)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
    ```
  * **User Experience:** The event opens prefilled in the user's default calendar application (e.g., Google Calendar, Samsung Calendar), where the user taps **Save**. **The feature succeeds 100% without requiring runtime permission grants.**
  * **When Read Permission is Denied:** Schedule queries inform the user: *"Calendar read permission is required to view upcoming events. Enable it in Settings -> Permissions."*

---

### 3.3 `com.android.alarm.permission.SET_ALARM`

* **Manifest Declaration:** `<uses-permission android:name="com.android.alarm.permission.SET_ALARM" />`
* **Protection Level:** Normal (Install-Time)
* **Triggering Features:** `AlarmTimerTool` (`set_alarm`, `set_timer`)
* **Exact Android APIs Invoked:**
  ```kotlin
  // Alarm
  val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
      putExtra(AlarmClock.EXTRA_HOUR, hour)
      putExtra(AlarmClock.EXTRA_MINUTES, minute)
      putExtra(AlarmClock.EXTRA_MESSAGE, message)
      putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
  context.startActivity(intent)

  // Countdown Timer
  val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
      putExtra(AlarmClock.EXTRA_LENGTH, durationSeconds)
      putExtra(AlarmClock.EXTRA_MESSAGE, message)
      putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }
  context.startActivity(intent)
  ```
* **User Rationale & Benefit:**  
  Allows setting wake-up alarms (*"Set an alarm for 6:30 AM"*) and countdown timers (*"Set a 20-minute tea timer"*).
* **Privacy & Security Controls:**
  * **Write-Only Capability:** The permission only allows setting alarms; it **cannot read** existing alarms, snoozed times, or user schedules.
  * **System Delegation:** The alarm is managed and sounded by the device's native clock app, not by AgentDesk background services.
* **Offline Degradation Behavior:**
  * Because this is a normal install-time permission, it is granted by default on all Android devices.
  * If the device lacks a compatible clock app capable of resolving `ACTION_SET_ALARM`, `AlarmTimerTool` catches `ActivityNotFoundException` and returns:
    > *"No compatible clock application found on this device to set the alarm."*

---

### 3.4 `android.permission.RECORD_AUDIO`

* **Manifest Declaration:** `<uses-permission android:name="android.permission.RECORD_AUDIO" />`
* **Protection Level:** Runtime / Dangerous
* **Triggering Features:** Chat Screen Voice Input, Offline Speech-to-Text
* **Exact Android APIs Invoked:** `android.speech.SpeechRecognizer` with `EXTRA_PREFER_OFFLINE = true` or on-device streaming PCM audio capture.
* **User Rationale & Benefit:**  
  Allows hands-free voice dictation for composing messages, taking notes, or asking questions.
* **Privacy & Security Controls:**
  * **RAM-Only Ephemeral Processing:** Raw audio stream frames exist exclusively in volatile memory (RAM) while being transcribed.
  * **Zero Audio Storage:** Audio data is **never written to internal flash storage, cache, or SQLite tables**.
  * **Zero Network Egress:** Transcriptions are generated using on-device models. Audio is never streamed to third-party cloud speech services.
* **Offline Degradation Behavior:**
  * **When Denied:** The microphone icon in `ChatScreen` displays an alert dialog explaining that voice dictation is disabled.
  * **Degradation:** The user simply types their prompts using the on-screen software keyboard. Core copilot functionality remains 100% operational.

---

### 3.5 `android.permission.READ_MEDIA_AUDIO`

* **Manifest Declaration:** `<uses-permission android:name="android.permission.READ_MEDIA_AUDIO" />`
* **Protection Level:** Runtime / Dangerous (API 33+)
* **Triggering Features:** `ShareReceiverActivity`, Audio Note Player
* **User Rationale & Benefit:**  
  Enables users to share local audio recordings or voice notes from their voice recorder app into AgentDesk to transcribe or attach to a note.
* **Privacy & Security Controls:**
  * Scoped strictly to audio files explicitly shared or selected by the user.
  * Replaces legacy broad `READ_EXTERNAL_STORAGE` on modern Android versions.
* **Offline Degradation Behavior:**
  * **When Denied:** AgentDesk cannot play shared audio recordings directly. Textual documents (.txt, .md, .docx, .pdf) continue to import seamlessly via the Storage Access Framework without media permissions.

---

### 3.6 `android.permission.POST_NOTIFICATIONS`

* **Manifest Declaration:** `<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />`
* **Protection Level:** Runtime / Dangerous (API 33+)
* **Triggering Features:** `IndexWorker` (Document Indexing Progress), Multi-Step Task Confirmations
* **Exact Android APIs Invoked:** `NotificationManager.notify(notificationId, notification)`
* **User Rationale & Benefit:**  
  Informs the user when a large batch of documents finishes offline semantic indexing, or when a background multi-step workflow pauses awaiting the user's manual confirmation.
* **Privacy & Security Controls:**
  * Notifications contain no unredacted personal information or sensitive document contents.
  * Only two dedicated channels are registered: `indexing_channel` and `alerts_channel`.
* **Offline Degradation Behavior:**
  * **When Denied:** System notifications are suppressed.
  * **In-App Fallback:** The application displays status badges and confirmation banners directly inside `ChatScreen` and `AuditScreen` whenever the app is open.

---

### 3.7 `android.permission.USE_BIOMETRIC` & `USE_FINGERPRINT`

* **Manifest Declarations:**
  ```xml
  <uses-permission android:name="android.permission.USE_BIOMETRIC" />
  <uses-permission android:name="android.permission.USE_FINGERPRINT" />
  ```
* **Protection Level:** Normal (Install-Time)
* **Triggering Features:** `AppLockManager`, `LockScreen`, Vault Export Authentication
* **Exact Android APIs Invoked:** `androidx.biometric.BiometricPrompt`
* **User Rationale & Benefit:**  
  Enables hardware-secured biometric authentication (fingerprint, face unlock) to unlock AgentDesk and access encrypted vaults, protecting sensitive personal knowledge from unauthorized physical device access.
* **Privacy & Security Controls:**
  * Biometric processing is handled 100% by the Android OS Trusted Execution Environment (TEE) / StrongBox KeyStore.
  * AgentDesk **never receives, sees, or stores raw biometric data**. The OS only returns a success/failure callback.
* **Offline Degradation Behavior:**
  * If biometric hardware is not present, disabled, or not enrolled, AgentDesk falls back automatically to the master PBKDF2-hashed PIN passcode.

---

### 3.8 `android.permission.PACKAGE_USAGE_STATS` (Special Access)

* **Manifest Declaration:**
  ```xml
  <uses-permission
      android:name="android.permission.PACKAGE_USAGE_STATS"
      tools:ignore="ProtectedPermissions" />
  ```
* **Protection Level:** Special App Access (AppOps `android:package_usage_stats`)
* **Triggering Features:** Ambient Habit Modeling (`HabitDao`, `UserHabitStatsEntity`)
* **Exact Android APIs Invoked:** `UsageStatsManager.queryUsageStats()`
* **User Rationale & Benefit:**  
  Allows the copilot to recognize ambient usage routines (for example, recognizing that the user regularly opens a work calendar at 9:00 AM or a music app at 6:00 PM), allowing proactive local action suggestions.
* **Privacy & Security Controls:**
  * **Strictly Local Aggregation:** Usage events are aggregated into integer counters and frequency buckets stored in `user_habit_stats`.
  * **No Telemetry:** Usage statistics are never uploaded or shared.
* **Offline Degradation Behavior:**
  * **When Denied:** This permission is NOT granted at install; the user must explicitly toggle it in **Android Settings &rarr; Apps &rarr; Special app access &rarr; Usage access**.
  * **Degradation:** If the user does not grant this special permission, ambient habit modeling is disabled. The copilot operates purely in reactive on-demand mode without habit suggestions.

---

## 4. Hardware Diagnostics & Device Profiling (Zero-Permission System Access)

AgentDesk monitors physical hardware metrics to maintain device health and prevent battery drain. These queries utilize standard Android system APIs that require **no special permissions**:

| Diagnostic Metric | System API Invoked | Purpose in AgentDesk | ResourceGovernor Threshold |
|---|---|---|---|
| **Battery Percentage & Charging State** | `context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))` | Prevents heavy LLM inference and document indexing when battery is low. | Pauses indexing and LLM if battery < 20% unless device is connected to a charger. |
| **Device Thermal State** | `PowerManager.getThermalStatus()` (API 29+) | Protects hardware from overheating and thermal throttling. | Pauses background indexing and complex SLM generation if thermal status $\ge$ `THERMAL_STATUS_SEVERE` (4). |
| **Available RAM** | `ActivityManager.getMemoryInfo(memoryInfo)` | Evaluates whether local SLM models can fit safely into memory without causing OS Out-Of-Memory (OOM) kills. | LLM disabled if available RAM < 500 MB; triggers Emergency Tier if RAM < 256 MB. |
| **Available Storage** | `StatFs(Environment.getDataDirectory().path)` | Ensures file chunking and database growth do not fill up the user's storage drive. | Background indexing pauses if free storage < 500 MB. |

### Privacy & Governance Safeguards
* **Local Diagnostics Export (`LocalDiagnosticsManager`):** Users can export their hardware and permission diagnostics on demand via Storage Access Framework (`OutputStream`).
* **PII Redaction on Diagnostic Bundles:** All diagnostic strings, permission logs, and error ring-buffers are evaluated by `Redactor` to strip credentials, tokens, and personal identifiers before export.

---

## 5. Storage Access Framework (SAF) vs. Broad Storage Permissions

AgentDesk **intentionally does not declare broad storage permissions**:
* `android.permission.READ_EXTERNAL_STORAGE` &rarr; **NOT DECLARED**
* `android.permission.WRITE_EXTERNAL_STORAGE` &rarr; **NOT DECLARED**
* `android.permission.MANAGE_EXTERNAL_STORAGE` &rarr; **NOT DECLARED**

### How AgentDesk Handles Files Safely
1. **User-Initiated Document Import:** When the user imports documents into the Library, AgentDesk launches `ActivityResultContracts.OpenDocument` / `OpenMultipleDocuments`. The system document picker runs out-of-process in system UI. AgentDesk only receives scoped `content://` URI grants for the specific files selected by the user.
2. **User-Initiated Export:** When exporting audit logs or encrypted `.agentdesk` vaults, AgentDesk uses `ActivityResultContracts.CreateDocument`. The user chooses the exact save destination.
3. **Hardened File Handling:**
   * **Rejection of `file://` URIs:** All `file://` schemes are rejected to prevent path traversal into private app sandboxes (`databases/`, `shared_prefs/`).
   * **Isolated Quarantine Buffer:** Shared files are copied into an isolated quarantine folder (`context.cacheDir/ingest_quarantine/`) with a strict **25 MB file cap**.
   * **Magic Byte Validation:** Files are verified using binary header signatures (`PK\x03\x04` for DOCX, `%PDF-` for PDF, UTF-8 validation for text/markdown).
   * **Decompression Bomb Protection:** DOCX zip archives are bounded to a maximum of 1,000 zip entries, a 50 MB uncompressed size limit, and a maximum 100:1 compression ratio.

---

## 6. Architecturally Forbidden Permissions Table

To safeguard users against unauthorized data harvesting, AgentDesk maintains a permanent blacklist of prohibited permissions. Any pull request introducing these permissions is automatically rejected:

| Forbidden Permission | Reason for Prohibition | AgentDesk Privacy Alternative |
|---|---|---|
| `android.permission.INTERNET` | **Zero-Cloud Egress Invariant.** Prevents any possibility of off-device data transmission. | All AI inference, RAG retrieval, and processing occurs 100% on-device. |
| `android.permission.SEND_SMS` | Prevents silent, automated SMS toll fraud or unauthorized messaging. | Opens `smsto:` system intent, requiring manual user review and tap to Send. |
| `android.permission.READ_SMS` | Prevents unauthorized scraping of incoming OTPs, two-factor codes, or personal messages. | No SMS reading is supported or permitted. |
| `android.permission.RECEIVE_SMS` | Prevents background intercept of incoming SMS messages. | Explicitly prohibited. |
| `android.permission.CALL_PHONE` | Prevents silent background calling or toll fraud. | Opens `tel:` in system dialer, requiring user to tap the Call button. |
| `android.permission.READ_CALL_LOG` | Call history is sensitive personal metadata subject to surveillance abuse. | Never requested or queried. |
| `android.permission.ACCESS_FINE_LOCATION` | Geolocation tracking is unnecessary for local copilot task orchestration. | Location features are omitted; users enter city names manually if desired. |
| `android.permission.ACCESS_BACKGROUND_LOCATION`| Prevents continuous tracking of user movement. | Permanently banned. |
| `android.permission.BIND_ACCESSIBILITY_SERVICE` | Accessibility abuse allows scraping other apps' screens and keystrokes. | Permanently banned; AgentDesk uses standard Android Intents and AppLaunch tools. |
| `android.permission.REQUEST_INSTALL_PACKAGES` | Prevents unauthorized installation of unknown third-party APKs. | Permanently banned. |

---

## 7. Compliance Verification & Test Evidence

The permissions and degradation behaviors documented above are continuously enforced and verified by automated unit and integration tests:

1. **`ZeroCloudEgressVerificationTest` (`:core:security`):**
   * Verifies that `android.permission.INTERNET` is not present in any manifest or merged build artifact.
   * Asserts that network socket creation throws `SecurityException`.
2. **`ToolExecutorIntentsTest` (`:tools`):**
   * Verifies that `CommunicationTool`, `AlarmTimerTool`, and `CalendarEventTool` construct valid system intents with `FLAG_ACTIVITY_NEW_TASK`.
   * Verifies that `skip_ui` cannot be triggered silently for communication tools.
3. **`ContactResolverTest` (`:tools`):**
   * Verifies that `ContactResolver` gracefully returns `Resolution.None` when `READ_CONTACTS` is ungranted.
   * Verifies that E.164 phone numbers bypass `ContactsContract` queries.
4. **`ResourceGovernorTest` (`:core:device`):**
   * Verifies that `canIndex()` and `canRunLlm()` return `false` when battery is < 20% (not charging) or thermal state is severe.
