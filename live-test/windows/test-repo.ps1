# Creates or deletes the throwaway Diversion repo of this run, through the API of the test
# environment. Create writes DV_TEST_REPO_ID and DV_TEST_BRANCH to GITHUB_ENV. Delete does
# nothing when DV_TEST_REPO_ID is empty, so it is safe to run after a failed create.
#
# Needs DV_TEST_API_TOKEN. DV_TEST_API_URL is optional (default https://api.test.diversion.dev/v0).

param(
    [Parameter(Mandatory)][ValidateSet('Create', 'Delete')][string]$Action
)

. "$PSScriptRoot/common.ps1"

$token = $env:DV_TEST_API_TOKEN
if (-not $token) { throw 'DV_TEST_API_TOKEN is empty' }
Write-Output "::add-mask::$token"
$apiUrl = if ($env:DV_TEST_API_URL) { $env:DV_TEST_API_URL.TrimEnd('/') } else { 'https://api.test.diversion.dev/v0' }
$headers = @{ Authorization = "Bearer $token"; Accept = 'application/json' }

if ($Action -eq 'Create') {
    $name = "tc-win-live-$env:GITHUB_RUN_ID-$env:GITHUB_RUN_ATTEMPT"
    $repo = Invoke-RestMethod -Method POST -Uri "$apiUrl/repos" -Headers $headers `
        -ContentType 'application/json' -Body (@{ repo_name = $name; description = 'TeamCity Windows live test' } | ConvertTo-Json)
    if ($repo.repo_id -notmatch '^dv\.repo\.[0-9a-f-]+$') { throw "Unexpected repo ID '$($repo.repo_id)'" }
    # Written first, so the delete step finds the repo even when a later line fails.
    Add-Content -Path $env:GITHUB_ENV -Value "DV_TEST_REPO_ID=$($repo.repo_id)"
    $branch = if ($repo.default_branch_name) { $repo.default_branch_name } else { 'main' }
    Add-Content -Path $env:GITHUB_ENV -Value "DV_TEST_BRANCH=$branch"
    Write-Output "Created repo $name ($($repo.repo_id)), branch $branch"
    exit 0
}

$repoId = $env:DV_TEST_REPO_ID
if (-not $repoId) {
    Write-Output 'No test repo to delete'
    exit 0
}
Invoke-RestMethod -Method DELETE -Uri "$apiUrl/repos/$repoId" -Headers $headers | Out-Null
Write-Output "Deleted repo $repoId"
exit 0
