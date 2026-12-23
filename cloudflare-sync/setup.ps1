# Automated Cloudflare Worker + D1 Setup for My Tasks (Windows PowerShell)
param(
    [string]$DbName = "mytasks-db",
    [string]$OwnerUserId = "owner"
)

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

Write-Host "1) Checking Cloudflare authentication..." -ForegroundColor Cyan
npx --yes wrangler whoami
if ($LASTEXITCODE -ne 0) {
    Write-Host "Opening browser for one-time Cloudflare login..." -ForegroundColor Yellow
    npx --yes wrangler login
}

Write-Host "2) Creating D1 database '$DbName' (or reusing if exists)..." -ForegroundColor Cyan
$createOut = npx --yes wrangler d1 create $DbName 2>&1 | Out-String
Write-Host $createOut

$dbIdMatch = [regex]::Match($createOut, 'database_id\s*=\s*"([^"]+)"')
if (-not $dbIdMatch.Success) {
    $listOut = npx --yes wrangler d1 list --json | Out-String
    $dbs = $listOut | ConvertFrom-Json
    $found = $dbs | Where-Object { $_.name -eq $DbName } | Select-Object -First 1
    if (-not $found) { throw "Could not determine D1 database_id for $DbName" }
    $dbId = $found.uuid
} else {
    $dbId = $dbIdMatch.Groups[1].Value
}

$wranglerPath = Join-Path $PSScriptRoot "wrangler.toml"
$wranglerText = Get-Content -Raw $wranglerPath
$wranglerText = [regex]::Replace($wranglerText, 'database_id\s*=\s*"[^"]+"', "database_id = `"$dbId`"")
Set-Content -Path $wranglerPath -Value $wranglerText -NoNewline

Write-Host "3) Applying multi-user D1 schema..." -ForegroundColor Cyan
npx --yes wrangler d1 execute $DbName --remote --file=schema.sql

Write-Host "4) Generating secure USER_TOKENS secret (owner: $OwnerUserId)..." -ForegroundColor Cyan
$bytes = New-Object byte[] 24
[System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
$token = -join ($bytes | ForEach-Object { $_.ToString("x2") })
$cleanOwner = ($OwnerUserId.Trim().ToLower() -replace '[^a-z0-9_-]', '')
if (-not $cleanOwner) { $cleanOwner = "owner" }
$userTokensJson = (@{ $token = $cleanOwner } | ConvertTo-Json -Compress)
$userTokensJson | npx --yes wrangler secret put USER_TOKENS

Write-Host "5) Deploying Worker..." -ForegroundColor Cyan
$deployOut = npx --yes wrangler deploy 2>&1 | Out-String
Write-Host $deployOut

$urlMatch = [regex]::Match($deployOut, 'https://[^\s]+\.workers\.dev')
$workerUrl = if ($urlMatch.Success) { $urlMatch.Value } else { "(check output above)" }

Write-Host "`n=== SETUP COMPLETE ===" -ForegroundColor Green
Write-Host "Server URL : $workerUrl"
Write-Host "Owner ID   : $cleanOwner"
Write-Host "API Token  : $token"
Write-Host "`nTo give isolated tokens to multiple users (e.g. you + spouse):" -ForegroundColor Cyan
Write-Host "  .\add-user.ps1 -Users `"omid`",`"wife`""
Write-Host "Paste Server URL and each user's token into My Tasks -> Settings -> Cloud Sync." -ForegroundColor Yellow
