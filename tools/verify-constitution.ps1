<#
.SYNOPSIS
  Verifies the constitution and its profiles against the approved hash manifest.

.DESCRIPTION
  Run in CI and pre-commit. Exits 1 if any constitution file differs from
  docs/constitution/CONSTITUTION.sha256.
  Only the human owner should ever run this with -Update.
#>
param([switch]$Update)

$ErrorActionPreference = 'Stop'
$root = (git rev-parse --show-toplevel).Trim()

$files = @('docs/ANTIGRAVITY_CONSTITUTION.md')
$profileDir = Join-Path $root 'docs/constitution/profiles'
if (Test-Path -LiteralPath $profileDir) {
    $files += Get-ChildItem -LiteralPath $profileDir -Filter *.md |
        ForEach-Object { "docs/constitution/profiles/$($_.Name)" }
}

$manifest = Join-Path $root 'docs/constitution/CONSTITUTION.sha256'

$current = $files | Sort-Object | ForEach-Object {
    $hash = (Get-FileHash -LiteralPath (Join-Path $root $_) -Algorithm SHA256).Hash.ToLower()
    "$hash  $_"
}

if ($Update) {
    Set-Content -LiteralPath $manifest -Value $current -Encoding utf8
    Write-Host 'Manifest updated. Review the diff and commit it yourself.'
    exit 0
}

if (-not (Test-Path -LiteralPath $manifest)) {
    Write-Host 'Manifest missing: docs/constitution/CONSTITUTION.sha256'
    exit 1
}

$expected = Get-Content -LiteralPath $manifest
$diff = Compare-Object -ReferenceObject $expected -DifferenceObject $current
if ($diff) {
    Write-Host 'Constitution changed without an approved manifest update:'
    $diff | ForEach-Object { Write-Host "  $($_.SideIndicator) $($_.InputObject)" }
    exit 1
}

Write-Host 'Constitution intact.'
exit 0
