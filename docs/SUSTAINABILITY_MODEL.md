# AgentDesk Open-Core & Sustainability Architecture

> **Status:** Final Strategic Specification (Phase 5)  
> **Philosophy:** Radical Privacy, Zero Surveillance Capitalism, and Economic Self-Sufficiency  
> **Licensing Strategy:** Dual-License / Open-Core Architecture (Open Security, Commercial Convenience)

---

## 1. Ethical Foundation: The Anti-Surveillance Imperative

AgentDesk was created to prove that modern agentic AI does not require the sacrifice of personal sovereignty. Traditional tech business models depend upon **surveillance capitalism**: capturing user telemetry, indexing behavioral habits, aggregating private communications, and auctioning predictive attention profiles to third-party ad networks.

### 1.1 Non-Negotiable Prohibitions

AgentDesk will **NEVER**:
1. Bundle ad SDKs (e.g. Google AdMob, Unity Ads, Meta Audience Network).
2. Integrate behavioral analytics or tracking SDKs (e.g. Firebase Analytics, Mixpanel, Amplitude, Adjust).
3. Sell, license, or broker user prompts, notes, tasks, documents, or sensor data.
4. Train remote machine learning models on customer data.
5. Offer "free tiers" subsidized by data extraction or user profiling.

---

## 2. Open-Core Architecture & Licensing Split

To guarantee verifiable trust while ensuring long-term financial sustainability for full-time maintainers, AgentDesk adopts a disciplined Open-Core structure.

```
┌────────────────────────────────────────────────────────────────────────┐
│                   AgentDesk Open Foundation (FOSS)                     │
│  License: Apache 2.0 / MIT (Permissive Open Source)                    │
│                                                                        │
│  - Core Deterministic PolicyEngine (:agent/policy)                     │
│  - Cryptographic Primitives & KeyStoreManager (:core/security)         │
│  - Room Database Schemas & Migrations (:core/persistence)              │
│  - Redaction Pipeline & PII Scrubbing (:core/security/Redactor)        │
│  - Red-Team Indirect Prompt Injection Corpus (RedTeamPromptInjection)  │
│  - Zero Cloud Egress Invariant Test Harness                            │
│  - Basic On-Device Assistant, Local Notes, & File Ingestion            │
└────────────────────────────────────────────────────────────────────────┘
                                    ▲
                                    │ Extends & builds on
                                    ▼
┌────────────────────────────────────────────────────────────────────────┐
│                   AgentDesk Professional Edition                       │
│  License: Commercial Proprietary Source-Available                     │
│                                                                        │
│  - Multi-Device Zero-Knowledge E2EE Sync (:feature:sync-e2ee)          │
│  - Quantized SLM Specialized Hardware Accelerators (NPU/GPU fine-tunes)│
│  - Advanced Multimodal Document OCR & Voice Assistant Engine           │
│  - Sandboxed Third-Party Plugin & Community Skill Marketplace          │
│  - Enterprise Compliance Export & Audit Verification Toolkit           │
└────────────────────────────────────────────────────────────────────────┘
```

### 2.1 Why Open-Source the Policy Engine and Crypto?

1. **Don't Trust, Verify**: Privacy claims cannot be proven through closed-source binaries. By releasing the policy engine, cryptographic key managers, and zero-egress verifiers as open source, independent security researchers, civil liberties organizations, and users can audit every line of security-critical code.
2. **Community Hardening**: Security vulnerabilities, prompt injection bypasses, and parser flaws are discovered and mitigated faster when reviewed by a global community of engineers.

---

## 3. Revenue & Monetization Streams

Financial sustainability is achieved without data exploitation through four transparent revenue models:

### 3.1 1. One-Time Purchase ("Pay Once, Own Forever")
- A clean, transparent one-time purchase price (e.g. \$29.99) granting lifetime access to the Professional Edition on Google Play and direct distribution channels.
- Avoids predatory recurring subscription fatigue.
- Includes 1 year of major SLM model pack updates and lifetime security patches.

### 3.2 2. Optional E2EE Cloud Sync Relay Subscription
- For users who prefer a managed zero-knowledge sync relay rather than self-hosting MinIO/WebDAV.
- Priced at actual hosting cost + nominal margin (e.g. \$2.00/month or \$20.00/year).
- Because the relay stores only opaque AES-256-GCM blobs, server infrastructure overhead is minimal.

### 3.3 3. Enterprise & Regulated Industry Deployment
- Tailored for legal firms, healthcare providers, investigative journalists, and government personnel requiring certified offline confidentiality.
- Includes custom deployment scripts, enterprise MDM integration policies, and verified hardware-backed HSM integration.

### 3.4 4. Privacy Tooling Grants & Open-Source Sponsorships
- Active pursuit of non-dilutive public-interest technology grants (e.g. Open Technology Fund, NLnet Foundation, Mozilla Technology Fund, Prototype Fund).
- GitHub Sponsors and community patron programs.

---

## 4. Security Researcher Recognition & Bug Bounty Program

Security is an ongoing discipline. AgentDesk maintains an active Vulnerability Reward Program to incentivize ethical disclosure.

### 4.1 Vulnerability Bounty Tiers

| Severity | Target Category | Example Attack Vector | Reward / Recognition |
| :--- | :--- | :--- | :--- |
| **Critical** | Remote Code Execution / Network Egress | Bypassing `ZeroCloudEgressVerificationTest` or forcing unauthorized outbound TCP/UDP socket egress. | \$2,500 + Hall of Fame |
| **High** | PolicyEngine Bypass / Prompt Injection | Circumventing `PolicyEngine.evaluate()` or executing a forbidden intent (`message.send_sms_silent`, etc.) via document ingestion. | \$1,000 + Hall of Fame |
| **Medium** | Cryptographic Weakness | Demonstrating non-constant-time comparison, IV reuse in AES-GCM, or salt predictability in PBKDF2 vault. | \$500 + Hall of Fame |
| **Low** | PII / Redactor Leakage | Finding edge-case regex bypass in `Redactor` that allows raw credit cards or SSNs to persist in plaintext logs. | \$200 + Hall of Fame |

### 4.2 Responsible Disclosure Protocol

- **Contact Point**: `security@agentdesk.local` / PGP Key Fingerprint published in `SECURITY.md`.
- **Response SLA**: Initial triage within 24 hours; validation and fix roadmap within 48 hours.
- **Remediation SLA**: Critical fixes released within 72 hours; public security advisory published concurrently.
