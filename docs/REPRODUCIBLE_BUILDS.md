# AgentDesk: Reproducible Builds & Deterministic Verification Guide

> **Document Version:** 1.0.0  
> **Status:** Production Standard  
> **Applies to:** AgentDesk Android Release Artifacts (`.apk`, `.aab`)  
> **Baseline Commit:** `22db85c04da397917302ae3e6c6a74eea7e15845` (and successors)

---

## 1. Executive Summary & Rationale

As an on-device, privacy-first personal AI copilot, AgentDesk enforces **Zero-Cloud Egress**. To provide end-to-end cryptographic trust, third-party security auditors, developers, and users must be able to independently compile the application from open source code and verify that the resulting binary is **bit-for-bit identical** to the official release published on Google Play and GitHub Releases.

A build is **reproducible** (or deterministic) if giving identical source code, build environment, and build instructions produces bit-for-bit identical output artifacts.

This document outlines:
1. Pinned build environment requirements (JDK, Gradle, SDK, OS variables).
2. Sources of build non-determinism in Android and how AgentDesk eliminates them.
3. Step-by-step instructions for compiling and validating artifact checksums.
4. Binary comparison using `diffoscope` and `apkdiff`.
5. Reference Docker recipe for hermetic build isolation.

---

## 2. Pinned Build Environment Specification

To guarantee deterministic bytecode and DEX generation, the build environment must match the official release matrix exactly:

| Component | Pinned Version | Hash / Distribution | Purpose |
| :--- | :--- | :--- | :--- |
| **Java Development Kit (JDK)** | OpenJDK 17.0.11+9 | Eclipse Temurin 17 (x86_64) | Java / Kotlin compiler bytecode generation |
| **Gradle** | 8.5.2 | Wrapper SHA-256 verification | Build task orchestration |
| **Android Gradle Plugin (AGP)** | 8.5.2 | Pinned in `gradle/libs.versions.toml` | Android resource compilation & packaging |
| **Kotlin Compiler** | 2.0.0 | Pinned in `gradle/libs.versions.toml` | Kotlin 2.0 Compose compiler plugin |
| **KSP (Kotlin Symbol Processing)**| 2.0.0-1.0.23 | Pinned in `gradle/libs.versions.toml` | Room & Hilt annotation codegen |
| **Android SDK Compile Level** | Android 16 (API 36) | Build-Tools 35.0.0 / 36.0.0 | System platform stubs |
| **Android SDK Target Level** | Android 15 (API 35) | `targetSdk = 35` | Runtime behavioral contract |
| **Android SDK Minimum Level** | Android 10 (API 29) | `minSdk = 29` | Runtime compatibility baseline |

---

## 3. Determinism & Non-Determinism Mitigations

Android builds can suffer from environmental variance if not strictly constrained:

### 3.1 ZIP Timestamp Normalization (`SOURCE_DATE_EPOCH`)
Standard zip archives (including `.apk` and `.aab`) embed file modification timestamps in their local headers. To ensure identical timestamps across builds, AgentDesk honors `SOURCE_DATE_EPOCH`:
```bash
# Set timestamp to commit time of the target git tag
export SOURCE_DATE_EPOCH=$(git log -1 --pretty=%ct)
```

### 3.2 Locale, Timezone, and File Encoding
Different developer machines run varying regional settings. The build system must be pinned to:
```properties
# Pinned in gradle.properties
systemProp.file.encoding=UTF-8
systemProp.user.language=en
systemProp.user.country=US
systemProp.user.timezone=UTC
```

### 3.3 Path Independence & File Order
* **Relative Source Paths:** Kotlin compiler flags (`-Xno-source-debug-extension` or standard source mappings) prevent leaking local machine file system paths into `.class` files.
* **Packaging Exclusions:** Non-deterministic build markers like `DebugProbesKt.bin` and VCS metadata are explicitly stripped in `app/build.gradle.kts`:
  ```kotlin
  packaging {
      resources {
          excludes += setOf(
              "/META-INF/{AL2.0,LGPL2.1}",
              "**/DebugProbesKt.bin",
              "**/*.version",
              "META-INF/*.version",
              "META-INF/INDEX.LIST",
              "META-INF/DEPENDENCIES"
          )
      }
  }
  ```

### 3.4 ProGuard / R8 Obfuscation Seeding
R8 code shrinking must execute with a fixed seed to produce identical class, method, and variable renaming:
```pro
# app/proguard-rules.pro
-repackageclasses ""
-allowaccessmodification
```

---

## 4. Step-by-Step Verification Instructions

### Step 1: Clone Repository & Checkout Target Release Tag
```bash
git clone https://github.com/agentdesk/agentdesk-android.git
cd agentdesk-android
git checkout tags/v0.1.0-mvp # Or target release tag
```

### Step 2: Set Environment Variables
```bash
export SOURCE_DATE_EPOCH=$(git log -1 --pretty=%ct)
export JAVA_HOME=/usr/lib/jvm/temurin-17-jdk-amd64
export ANDROID_HOME=$HOME/Android/Sdk
export PATH=$JAVA_HOME/bin:$PATH
```

### Step 3: Verify Gradle Wrapper Integrity
Ensure the Gradle distribution matches the recorded SHA-256 hash:
```bash
sha256sum gradle/wrapper/gradle-wrapper.jar
# Confirm matches official distribution hash
```

### Step 4: Build Unsigned / Deterministic Artifact
Run the release build without local signing keys to produce the unsigned APK:
```bash
./gradlew clean assembleRelease --no-daemon \
  -Dfile.encoding=UTF-8 \
  -Duser.language=en \
  -Duser.country=US \
  -Duser.timezone=UTC
```

The resulting compiled artifact is generated at:
`app/build/outputs/apk/release/app-release-unsigned.apk`

---

## 5. Artifact Verification & Differential Analysis

When comparing an independently built APK against an officially released signed APK, note that the APK Signature Scheme v2/v3 blocks are appended to the signed binary. Therefore, comparison is performed either by:
1. Stripping the signing block before hashing, OR
2. Using `apksig` / `apkdiff` / `diffoscope` to compare inner DEX and resources.

### 5.1 Comparing Inner Bytecode & DEX Hashes

Extract and compare the SHA-256 digests of all compiled DEX files and Android resources:

```bash
# Extract locally compiled classes
mkdir -p /tmp/local_apk && unzip -q app/build/outputs/apk/release/app-release-unsigned.apk -d /tmp/local_apk
sha256sum /tmp/local_apk/classes*.dex /tmp/local_apk/resources.arsc

# Extract official released APK
mkdir -p /tmp/official_apk && unzip -q official-app-release.apk -d /tmp/official_apk
sha256sum /tmp/official_apk/classes*.dex /tmp/official_apk/resources.arsc
```

**Verification Gate:**  
The SHA-256 hashes of `classes.dex`, `classes2.dex`, and `resources.arsc` must match with 100% precision.

### 5.2 Deep Inspection with diffoscope

`diffoscope` performs recursive structural diffs across archives:

```bash
diffoscope app/build/outputs/apk/release/app-release-unsigned.apk official-app-release.apk
```

If the build is bit-for-bit identical, `diffoscope` outputs zero differences (aside from the cryptographic signing block).

### 5.3 Automated Signature Verification (`apksigner`)

Verify that the official artifact satisfies all signature scheme invariants:

```bash
apksigner verify --verbose --print-certs official-app-release.apk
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

## 6. Hermetic Containerized Build (Reference Dockerfile)

For complete isolation from host operating system variances, execute reproducible builds inside a containerized environment:

```dockerfile
# syntax=docker/dockerfile:1.4
FROM eclipse-temurin:17-jdk-jammy AS build-env

ENV DEBIAN_FRONTEND=noninteractive
ENV ANDROID_HOME=/opt/android-sdk
ENV PATH=${PATH}:${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools

# Install system dependencies
RUN apt-get update && apt-get install -y --no-install-recommends \
    git \
    unzip \
    curl \
    diffoscope \
    && rm -rf /var/lib/apt/lists/*

# Install Android Commandline Tools (API 36, Build-Tools 35.0.0 / 36.0.0)
RUN mkdir -p ${ANDROID_HOME}/cmdline-tools && \
    curl -o /tmp/tools.zip https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip && \
    unzip -q /tmp/tools.zip -d ${ANDROID_HOME}/cmdline-tools && \
    mv ${ANDROID_HOME}/cmdline-tools/cmdline-tools ${ANDROID_HOME}/cmdline-tools/latest && \
    rm /tmp/tools.zip && \
    yes | sdkmanager --licenses > /dev/null && \
    sdkmanager "platforms;android-36" "platforms;android-35" "build-tools;35.0.0" "platform-tools"

WORKDIR /workspace
COPY . .

# Set reproducible environment variables
ENV LC_ALL=C
ENV TZ=UTC
ENV SOURCE_DATE_EPOCH=1700000000

# Execute deterministic build
RUN ./gradlew clean assembleRelease --no-daemon \
    -Dfile.encoding=UTF-8 \
    -Duser.language=en \
    -Duser.country=US \
    -Duser.timezone=UTC

CMD ["sha256sum", "app/build/outputs/apk/release/app-release-unsigned.apk"]
```

Build and run:
```bash
docker build -t agentdesk-reproducible .
docker run --rm agentdesk-reproducible
```

---

## 7. Software Bill of Materials (SBOM) & Checksums Manifest

Every official release publishes a machine-readable Software Bill of Materials (SBOM) and a cryptographically verified `checksums.txt` signed with the project release GPG key:

```text
# Example checksums.txt published with official releases
5e8a71b829...app-release.apk
9c1d04f23a...app-release.aab
4a2b91d811...agentdesk-sbom-dependencies.txt
```

Verify the manifest signature:
```bash
gpg --verify checksums.txt.asc checksums.txt
sha256sum -c checksums.txt
```
