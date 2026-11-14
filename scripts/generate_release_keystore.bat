@echo off
REM ==============================================================================
REM AgentDesk Production Release Keystore Generator
REM ==============================================================================
REM Generates an industry-standard PKCS12 release keystore using 4096-bit RSA.
REM Output keystore should be kept in secure, air-gapped offline storage.
REM ==============================================================================

setlocal enabledelayedexpansion

set KEYSTORE_NAME=agentdesk-release.jks
set KEY_ALIAS=agentdesk-release-key
set VALIDITY_DAYS=9125
REM 9125 days = 25 years

echo [*] Generating AgentDesk Release Keystore (%KEYSTORE_NAME%)...
keytool -genkeypair ^
    -alias %KEY_ALIAS% ^
    -keyalg RSA ^
    -keysize 4096 ^
    -sigalg SHA256withRSA ^
    -validity %VALIDITY_DAYS% ^
    -storetype PKCS12 ^
    -keystore %KEYSTORE_NAME% ^
    -dname "CN=AgentDesk Release, OU=Security, O=AgentDesk, C=US"

if %ERRORLEVEL% EQU 0 (
    echo [✓] Keystore generated successfully: %KEYSTORE_NAME%
    echo [*] Certificate Fingerprints (SHA-256):
    keytool -list -v -keystore %KEYSTORE_NAME% -alias %KEY_ALIAS%
) else (
    echo [!] Keystore generation failed!
    exit /b %ERRORLEVEL%
)

endlocal
