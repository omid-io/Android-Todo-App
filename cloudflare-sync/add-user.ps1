# Manage multi-user tokens on a single Cloudflare Worker + D1 instance
# Example:
#   .\add-user.ps1 -Users "omid","wife"
param(
    [Parameter(Mandatory = $true)][string[]]$Users
)

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$map = @{}
Write-Host "`n=== GENERATING ISOLATED USER TOKENS ===" -ForegroundColor Cyan
foreach ($u in $Users) {
    $cleanUser = ($u.Trim().ToLower() -replace '[^a-z0-9_-]', '')
    if (-not $cleanUser) { throw "Invalid user id: $u" }
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $token = -join ($bytes | ForEach-Object { $_.ToString("x2") })
    $map[$token] = $cleanUser
    Write-Host ("  {0,-16} -> {1}" -f $cleanUser, $token) -ForegroundColor Green
}

$json = $map | ConvertTo-Json -Compress
$json | npx --yes wrangler secret put USER_TOKENS

Write-Host "`nDone! Save the tokens above — each user gets their own isolated workspace." -ForegroundColor Yellow
