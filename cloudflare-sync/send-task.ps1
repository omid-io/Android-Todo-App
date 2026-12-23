param(
    [Parameter(Mandatory = $true)][string]$ServerUrl,
    [Parameter(Mandatory = $true)][string]$Token,
    [Parameter(Mandatory = $true)][string]$Title,
    [string]$Description = "",
    [string]$CategorySyncId = "uncategorized"
)

$ErrorActionPreference = "Stop"
$uri = $ServerUrl.TrimEnd("/") + "/api/tasks"
$body = @{
    title = $Title
    description = $Description
    categorySyncId = $CategorySyncId
} | ConvertTo-Json -Compress

$resp = Invoke-RestMethod -Uri $uri -Method Post -Headers @{
    Authorization = "Bearer $Token"
    "Content-Type" = "application/json; charset=utf-8"
} -Body ([System.Text.Encoding]::UTF8.GetBytes($body)) -TimeoutSec 15

$resp | ConvertTo-Json
