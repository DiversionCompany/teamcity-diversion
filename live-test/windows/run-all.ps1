# Starts TeamCity, then runs the Diversion tests when RUN_DIVERSION_TESTS is 'true'. Both run in
# one step, because the runner ends the processes of a step when the step ends.

param(
    [Parameter(Mandatory)][string]$PluginZip
)

. "$PSScriptRoot/common.ps1"

# TeamCity must not get the token in its environment: the agent reports its environment to the
# server as agent parameters. Only the tests get it back.
$token = $env:DV_TEST_API_TOKEN
Remove-Item Env:DV_TEST_API_TOKEN -ErrorAction SilentlyContinue

& "$PSScriptRoot/start-teamcity.ps1" -PluginZip $PluginZip
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

if ($env:RUN_DIVERSION_TESTS -ne 'true') {
    exit 0
}
$env:DV_TEST_API_TOKEN = $token
& "$PSScriptRoot/run-diversion-tests.ps1"
exit $LASTEXITCODE
