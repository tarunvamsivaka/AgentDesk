<#
.SYNOPSIS
    Installs the lean arm64-v8a debug APK onto a USB-attached Android phone/emulator,
    runs instrumented tests across :core:persistence, :knowledge, and :app, and prints
    launch commands for MainActivity and AssistantOverlayActivity.
#>
[CmdletBinding()]
param()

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

    Write-Host "`n=== 2. Locating & Installing Debug APK ===" -ForegroundColor Cyan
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

    Write-Host "=== 5. Manual Launch Commands ===" -ForegroundColor Cyan
    Write-Host "Launch MainActivity:"
    Write-Host "  adb -s $serial shell am start -n com.agentdesk.app.debug/com.agentdesk.app.MainActivity"
    Write-Host "Launch AssistantOverlayActivity (ASSIST):"
    Write-Host "  adb -s $serial shell am start -a android.intent.action.ASSIST -n com.agentdesk.app.debug/com.agentdesk.app.overlay.AssistantOverlayActivity"

    exit $overallExit
} finally {
    Pop-Location
}
