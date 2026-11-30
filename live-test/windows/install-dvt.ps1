# Installs dvt (the Diversion CLI of the test environment) with the official install script,
# and puts it on the PATH of the next steps. The TeamCity server and agent inherit that PATH.

. "$PSScriptRoot/common.ps1"

# https://get.diversion.dev/get_dv.ps1 redirects to a page that does not exist (404), so take the
# same script from the bucket that get_dv.sh comes from.
$content = (Invoke-WebRequest -Uri 'https://dv-binaries.s3.us-east-2.amazonaws.com/get_dv.ps1' -UseBasicParsing).Content
if ($content -is [byte[]]) {
    $content = [Text.Encoding]::ASCII.GetString($content)
}
& ([ScriptBlock]::Create($content)) test

$dvDir = Join-Path $HOME '.diversion\bin'
$dvt = Join-Path $dvDir 'dvt.exe'
if (-not (Test-Path $dvt)) {
    throw "The install script did not write $dvt"
}
Add-Content -Path $env:GITHUB_PATH -Value $dvDir
$env:PATH = "$dvDir;$env:PATH"

$version = & dvt version 2>&1
if ($LASTEXITCODE -ne 0) {
    throw "dvt version failed: $version"
}
Write-Output "dvt version: $version"
Write-Output "dvt path: $((Get-Command dvt).Source)"
exit 0
