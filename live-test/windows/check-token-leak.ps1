# Fails when a TeamCity log holds the Diversion API token. Runs before the logs are uploaded, so a
# leaked token never reaches the artifact. Prints only file names, never the matching lines.

. "$PSScriptRoot/common.ps1"

$token = $env:DV_TEST_API_TOKEN
if (-not $token) {
    Write-Output 'No DV_TEST_API_TOKEN: no token to look for in the logs'
    exit 0
}

$dirs = @(
    (Join-Path $TcHome 'logs')
    (Join-Path $TcAgentHome 'logs')
    # Build logs that TeamCity keeps in its own format.
    (Join-Path $TcData 'system\artifacts')
) | Where-Object { Test-Path $_ }
if (-not $dirs) {
    Write-Output 'No TeamCity log dirs: nothing to check'
    exit 0
}

$files = @(Get-ChildItem -LiteralPath $dirs -Recurse -File -Force)
$leaks = @($files | Where-Object { Select-String -LiteralPath $_.FullName -SimpleMatch -Pattern $token -Quiet })
if ($leaks.Count -gt 0) {
    $leaks | ForEach-Object { Write-Output "::error::The Diversion API token is in $($_.FullName)" }
    exit 1
}
Write-Output "The token is in none of the $($files.Count) log files"
exit 0
