# AgentDesk Project Map

A plain-English guide to every folder in `C:\AgentDesk` so you can find any screen, feature, or setting in seconds.

## 1. The Android App Code (12 Clean Modules)

```text
C:\AgentDesk
├── app/                     Main Android app entry point, bottom navigation, theme colors,
│                            Tools Hub screen, and Floating Assistant Overlay
├── feature/                 The 3 main user screens (each in its own clean folder)
│   ├── chat/                Chat screen, quick-action chips, confirmation popups
│   ├── library/             Document importer & expandable Notes screen
│   └── settings/            PIN App Lock, Vault Backup, Rules, Audit Log, Permissions
├── agent/                   The AI brain: rule engine, safety policy checks, local AI
│                            model loaders, and screen-control Action Agent loop
├── tools/                   All offline actions (alarms, reminders, WhatsApp/SMS drafts,
│                            scam guard, receipt ledger, study flashcards, file organizer)
├── knowledge/               Private on-device search & PDF/document/screenshot indexing
└── core/                    Shared building blocks used by every screen
    ├── common/              Shared data types and interfaces
    ├── device/              4 GB RAM profiler & battery/thermal resource governor
    ├── persistence/         Encrypted local Room/SQLCipher database (v17) & audit chain
    ├── security/            PIN lock, encryption, secret redaction, zero-cloud checks
    └── settings/            Saved user preferences and consent toggles
```

## 2. Documentation & Build Support

```text
├── docs/
│   ├── guide/               User Guide, Architecture, Model Setup, and development plans
│   ├── security/            Privacy Policy, Threat Model, Play Store Data Safety & permissions
│   └── release/             Release Runbook, Signing Guide, Benchmarks & QA checklist
├── scripts/                 Helper scripts for keystore setup, device checks & release gates
├── gradle/                  Gradle wrapper & shared library version catalog (libs.versions.toml)
├── .github/workflows/       Automated CI tests and GitHub Release pipeline
├── README.md                Project overview & quick start
├── CHANGELOG.md             Version history
└── SECURITY.md              Security & responsible disclosure policy
```

## Where to Look When You Want to Change Something

- **Colors, fonts, or light/dark theme:** `app/src/main/java/com/agentdesk/app/ui/theme/Color.kt` and `AgentDeskTheme.kt`
- **Bottom navigation tabs:** `app/src/main/java/com/agentdesk/app/navigation/AppNavHost.kt`
- **Chat screen & quick buttons:** `feature/chat/src/main/java/com/agentdesk/feature/chat/ChatScreen.kt`
- **Offline Tools Hub (10 utility cards):** `app/src/main/java/com/agentdesk/app/ui/hub/ToolsHubScreen.kt`
- **Library & Notes screen:** `feature/library/src/main/java/com/agentdesk/feature/library/LibraryScreen.kt`
- **Settings & Privacy screen:** `feature/settings/src/main/java/com/agentdesk/feature/settings/SettingsScreen.kt`
- **Floating Assistant Overlay:** `app/src/main/java/com/agentdesk/app/overlay/AssistantOverlayActivity.kt`
