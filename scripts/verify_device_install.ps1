<#
.SYNOPSIS
    Installs the lean arm64-v8a debug APK (or inspects/installs the release APK with -Release)
    onto a USB-attached Android phone/emulator, runs instrumented tests on debug builds,
    and prints the v3.0 Physical-Device Smoke Test Checklist.
#>
[CmdletBinding()]
param(
    [switch]$Release
)

$ErrorActionPreference = "Stop"

$repoRoot = Split-Path -Parent $PSScriptRoot
Push-Location $repoRoot

try {
    Write-Host "=== 1. Checking ADB Device Connection ===" -ForegroundColor Cyan
    $adbLines = (& adb devices) -split "`r?`n" | Where-Object { $_ -match "\tdevice$" }
    if (-not $adbLines -or $adbLines.Count -eq 0) {
        Write-Host ""
        Write-Host "No Android phone or emulator detected via ADB." -ForegroundColor Yellow
        Write-Host "To connect your physical Android phone:"
        Write-Host "  1. Enable Developer Options (Settings -> About phone -> tap Build number 7 times)."
        Write-Host "  2. Enable USB Debugging (Settings -> System -> Developer options -> USB debugging)."
        Write-Host "  3. Connect via USB cable and tap 'Allow USB debugging' on the phone prompt."
        Write-Host "  4. Re-run: .\scripts\verify_device_install.ps1"
        exit 1
    }

    $serial = ($adbLines[0] -split "\t")[0].Trim()
    Write-Host "Attached device: $serial" -ForegroundColor Green

    Write-Host "`n=== 2. Locating & Installing APK ===" -ForegroundColor Cyan
    if ($Release) {
        $releaseApk = Join-Path $repoRoot "app\build\outputs\apk\release\app-arm64-v8a-release-unsigned.apk"
        $signedReleaseApk = Join-Path $repoRoot "app\build\outputs\apk\release\app-arm64-v8a-release.apk"
        $targetApk = if (Test-Path $signedReleaseApk) {
            $signedReleaseApk
        } elseif (Test-Path $releaseApk) {
            $releaseApk
        } else {
            Write-Host "No release APK found. Building app-arm64-v8a-release-unsigned.apk..." -ForegroundColor Yellow
            & .\gradlew.bat --no-daemon assembleRelease -PenableAbiSplits=true
            if ($LASTEXITCODE -ne 0) { throw "assembleRelease failed with exit code $LASTEXITCODE" }
            $releaseApk
        }
        $sizeMb = [math]::Round((Get-Item $targetApk).Length / 1MB, 2)
        Write-Host "Release APK: $targetApk ($sizeMb MB)" -ForegroundColor Green
        if ($targetApk -like "*-unsigned.apk") {
            Write-Host "NOTE: This APK is unsigned. Sign with apksigner before installing on a non-rooted device:" -ForegroundColor Yellow
            Write-Host "  apksigner sign --ks <your-keystore.jks> --out app-arm64-v8a-release.apk $targetApk"
        } else {
            & adb -s $serial install -r $targetApk
            if ($LASTEXITCODE -ne 0) { throw "adb install failed with exit code $LASTEXITCODE" }
        }
    } else {
        $arm64Apk = Join-Path $repoRoot "app\build\outputs\apk\debug\app-arm64-v8a-debug.apk"
        $universalApk = Join-Path $repoRoot "app\build\outputs\apk\debug\app-debug.apk"
        $apkToInstall = if (Test-Path $arm64Apk) {
            $arm64Apk
        } elseif (Test-Path $universalApk) {
            $universalApk
        } else {
            Write-Host "No debug APK found. Building app-arm64-v8a-debug.apk..." -ForegroundColor Yellow
            & .\gradlew.bat --no-daemon assembleDebug -PenableAbiSplits=true
            if ($LASTEXITCODE -ne 0) { throw "assembleDebug failed with exit code $LASTEXITCODE" }
            $arm64Apk
        }

        Write-Host "Installing: $apkToInstall"
        & adb -s $serial install -r $apkToInstall
        if ($LASTEXITCODE -ne 0) { throw "adb install failed with exit code $LASTEXITCODE" }

        Write-Host "`n=== 3. Running Instrumented Android Tests ===" -ForegroundColor Cyan
        $testTasks = @(
            ":core:persistence:connectedDebugAndroidTest",
            ":knowledge:connectedDebugAndroidTest",
            ":app:connectedDebugAndroidTest"
        )
        $results = @()
        $overallExit = 0

        foreach ($task in $testTasks) {
            Write-Host "Running $task ..." -ForegroundColor Cyan
            & .\gradlew.bat --no-daemon $task
            $ec = $LASTEXITCODE
            $status = if ($ec -eq 0) { "PASS" } else { "FAIL (exit $ec)" }
            if ($ec -ne 0) { $overallExit = 1 }
            $results += [PSCustomObject]@{ Task = $task; Status = $status }
        }

        Write-Host "`n=== 4. Instrumented Verification Summary ===" -ForegroundColor Cyan
        $results | Format-Table -AutoSize
    }

    Write-Host "`n=== 5. Manual Launch Commands ===" -ForegroundColor Cyan
    $pkg = if ($Release) { "com.agentdesk.app" } else { "com.agentdesk.app.debug" }
    Write-Host "Launch MainActivity:"
    Write-Host "  adb -s $serial shell am start -n $pkg/com.agentdesk.app.MainActivity"
    Write-Host "Launch AssistantOverlayActivity (ASSIST):"
    Write-Host "  adb -s $serial shell am start -a android.intent.action.ASSIST -n $pkg/com.agentdesk.app.overlay.AssistantOverlayActivity"

    Write-Host "`n=== 6. v3.0 Physical-Device Smoke Test Checklist ===" -ForegroundColor Cyan
    Write-Host "  [ ] (a) Open Health tab and verify detected RamCapabilityTier (4GB / 6GB / 8GB / 12GB+) and unlocked capabilities."
    Write-Host "  [ ] (b) Sideload a quantized SLM (.task) via Settings -> Local Model Sideload (SAF) + verify SHA-256."
    Write-Host "  [ ] (c) Open Settings -> Cross-App UI Automation (Accessibility) -> Open Accessibility Settings -> enable AgentDesk Action Agent."
    Write-Host "  [ ] (d) Run 'Message TARUN Hello on WhatsApp' in Chat -> verify floating TYPE_ACCESSIBILITY_OVERLAY pill pauses at AWAITING_CONFIRMATION before tapping Send."

    exit $(if ($overallExit) { $overallExit } else { 0 })
} finally {
    Pop-Location
}
