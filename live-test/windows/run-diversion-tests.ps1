# Runs the Diversion checkout cases through a real TeamCity server and agent on Windows, against
# the Diversion test environment. start-teamcity.ps1 must have run in an earlier step.
#
# Needs:
#   DV_TEST_API_TOKEN       Diversion API token (dvk_...) of the test environment. Never printed.
#   DV_TEST_REPO_ID         dv.repo.<uuid> of the throwaway repo (test-repo.ps1 Create sets it)
# Optional:
#   DV_TEST_BRANCH          branch to build (default main; test-repo.ps1 Create sets it)
#   DV_TEST_API_URL         default https://api.test.diversion.dev/v0
#   DV_TEST_SERVER_ADDRESS  default empty: dvt signs in to the test environment by itself
#   DV_TEST_LARGE_MB        size of the commit that the stop case downloads (default 500)
#   TC_TOKEN                TeamCity super user token (start-teamcity.ps1 sets it)

. "$PSScriptRoot/common.ps1"

$token = $env:DV_TEST_API_TOKEN
if (-not $token) { throw 'DV_TEST_API_TOKEN is empty' }
Write-Output "::add-mask::$token"
$repoId = $env:DV_TEST_REPO_ID
if ($repoId -notmatch '^dv\.repo\.[0-9a-f-]+$') { throw "DV_TEST_REPO_ID must look like dv.repo.<uuid>, got '$repoId'" }
$branch = if ($env:DV_TEST_BRANCH) { $env:DV_TEST_BRANCH } else { 'main' }
$apiUrl = if ($env:DV_TEST_API_URL) { $env:DV_TEST_API_URL } else { 'https://api.test.diversion.dev/v0' }
$serverAddress = $env:DV_TEST_SERVER_ADDRESS
$largeMb = if ($env:DV_TEST_LARGE_MB) { [int]$env:DV_TEST_LARGE_MB } else { 500 }

$start = Get-Date
$work = 'C:\lt'
$wc = Join-Path $work 'wc'
$junctionTarget = Join-Path $work 'junction-target'
$buildLogs = Join-Path $TcHome 'logs\builds'
$modes = [ordered]@{
    'agent-side'  = @{ BuildType = 'DvLive_Agent'; CheckoutMode = 'ON_AGENT'; Dir = (Join-Path $work 'co-agent') }
    'server-side' = @{ BuildType = 'DvLive_Server'; CheckoutMode = 'ON_SERVER'; Dir = (Join-Path $work 'co-server') }
}
New-Item -ItemType Directory -Force -Path $work, $buildLogs, $junctionTarget | Out-Null
Set-Content -Path (Join-Path $junctionTarget 'keep.txt') -Value 'must survive the clean checkout'

$results = [System.Collections.Generic.List[object]]::new()
# Differences that an earlier case already reported, per mode. A later case fails only on new ones,
# so one failure does not fail every case after it.
$knownDiffs = @{}
foreach ($mode in $modes.Keys) { $knownDiffs[$mode] = [System.Collections.Generic.HashSet[string]]::new() }
# What dv recorded for the newest commit, to tell a commit problem from a checkout problem.
$commitEvidence = @{ Text = '' }

function Add-Result {
    param([string]$Case, [string]$Mode, [bool]$Ok, [string]$Detail)
    $results.Add([pscustomobject]@{ Case = $Case; Mode = $Mode; Ok = $Ok; Detail = $Detail })
    $word = if ($Ok) { 'PASS' } else { 'FAIL' }
    Write-Output "[$word] $Case ($Mode): $Detail"
}

# Runs dvt with the given arguments and returns its output as text. Throws when dvt fails.
# A simple function (no param block), so arguments such as --ref reach dvt unchanged.
function Invoke-Dvt {
    $output = (& dvt @args 2>&1 | Out-String).Trim()
    if ($LASTEXITCODE -ne 0) {
        throw "dvt $($args[0]) failed with code $LASTEXITCODE`: $output"
    }
    $output
}

# --- Files ----------------------------------------------------------------------------------

function Write-TextFile {
    param([string]$RelativePath, [string]$Text)
    $path = Join-Path $wc $RelativePath
    New-Item -ItemType Directory -Force -Path (Split-Path $path) | Out-Null
    [IO.File]::WriteAllText($path, $Text, [Text.UTF8Encoding]::new($false))
}

function Move-WcFile {
    param([string]$From, [string]$To)
    $target = Join-Path $wc $To
    New-Item -ItemType Directory -Force -Path (Split-Path $target) | Out-Null
    [IO.File]::Move((Join-Path $wc $From), $target)
}

# Relative path -> SHA-256 of every file in $Dir, without the top-level .diversion folder. Keys
# compare with case, so a case-only rename that did not reach the checkout dir shows as a diff.
function Get-Snapshot {
    param([string]$Dir)
    $snapshot = [System.Collections.Generic.SortedDictionary[string, string]]::new([StringComparer]::Ordinal)
    if (-not (Test-Path $Dir)) { return , $snapshot }
    $root = (Get-Item $Dir).FullName.TrimEnd('\')
    Get-ChildItem -LiteralPath $root -Recurse -File -Force | ForEach-Object {
        $relative = $_.FullName.Substring($root.Length + 1)
        if ($relative -notlike '.diversion\*') {
            $snapshot[$relative] = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash
        }
    }
    , $snapshot
}

function Compare-Snapshot {
    param($Expected, $Actual)
    $diffs = [System.Collections.Generic.List[string]]::new()
    foreach ($key in $Expected.Keys) {
        if (-not $Actual.ContainsKey($key)) { $diffs.Add("missing '$key'") }
        elseif ($Actual[$key] -ne $Expected[$key]) { $diffs.Add("different content '$key'") }
    }
    foreach ($key in $Actual.Keys) {
        if (-not $Expected.ContainsKey($key)) { $diffs.Add("extra '$key'") }
    }
    , $diffs
}

# Commits every change in the working copy and returns the new commit ID (dv.commit.N).
function New-Commit {
    param([string]$Message)
    Push-Location $wc
    try {
        $output = ''
        for ($attempt = 1; $attempt -le 5; $attempt++) {
            # The dv agent finds local changes through file events; status waits until it is synced.
            Start-Sleep -Seconds 2
            Invoke-Dvt status | Out-Null
            $output = (& dvt commit -a -m $Message 2>&1 | Out-String).Trim()
            if ($output -match 'New commit ID: (dv\.commit\.\d+)') { return $Matches[1] }
        }
        throw "dvt commit made no commit for '$Message': $output"
    } finally {
        Pop-Location
    }
}

# Logs what dv recorded for $Commit and whether the working copy still has changes.
function Save-CommitEvidence {
    param([string]$Commit)
    Push-Location $wc
    try {
        $show = Invoke-Dvt show $Commit '--name-status' '--color' 'never'
        $status = Invoke-Dvt status '--nowait'
    } catch {
        $show = "dvt show failed: $_"
        $status = ''
    } finally {
        Pop-Location
    }
    Write-Output "dvt show $Commit --name-status:`n$show"
    Write-Output "dvt status after the commit:`n$status"
    $changes = @($show -split "`r?`n" | Where-Object { $_ -match '^\s*[AMDRC]\d*\s' } | ForEach-Object { $_.Trim() -replace '\s+', ' ' })
    $commitEvidence.Text = $changes -join ', '
}

# --- TeamCity -------------------------------------------------------------------------------

function Get-Build {
    param([string]$Id)
    Invoke-Tc -Path "/app/rest/builds/id:$Id`?fields=id,state,status,statusText,revisions(revision(version,internalVersion)),canceledInfo(text)"
}

function Get-BuildRevision {
    param($Build)
    $revisions = $Build.PSObject.Properties['revisions']
    if (-not $revisions -or -not $revisions.Value.PSObject.Properties['revision']) { return '' }
    # 'version' is the display name, for example "Commit #2 (dv.commit.2)".
    $revision = @($revisions.Value.revision)[0]
    if ($revision.PSObject.Properties['internalVersion']) { return $revision.internalVersion }
    ([regex]::Match($revision.version, 'dv\.commit\.\d+')).Value
}

function Save-BuildLog {
    param([string]$Id)
    try {
        Invoke-Tc -Path "/httpAuth/downloadBuildLog.html?buildId=$Id" -Accept 'text/plain' |
            Set-Content -Path (Join-Path $buildLogs "build-$Id.log") -Encoding utf8
    } catch {
        # Write-Host, not Write-Output: Wait-Build returns what this function outputs.
        Write-Host "Could not save the log of build $Id`: $_"
    }
}

function Start-Build {
    param([string]$BuildType, [switch]$Clean, [hashtable]$Parameters = @{})
    $body = @{ buildType = @{ id = $BuildType }; triggeringOptions = @{ cleanSources = [bool]$Clean } }
    if ($Parameters.Count -gt 0) {
        $body.properties = @{ property = @($Parameters.GetEnumerator() | ForEach-Object { @{ name = $_.Key; value = $_.Value } }) }
    }
    (Invoke-Tc -Method POST -Path '/app/rest/buildQueue' -Body $body).id
}

function Wait-Build {
    param([string]$Id, [int]$TimeoutSec = 600)
    $build = Wait-Until -What "build $Id to finish" -TimeoutSec $TimeoutSec -IntervalSec 3 -Condition {
        $b = Get-Build $Id
        if ($b.state -eq 'finished') { $b }
    }
    Save-BuildLog $Id
    $build
}

# Runs one build of $Mode at $Commit and checks that its checkout dir holds exactly $Expected.
function Test-Checkout {
    param([string]$Case, [string]$Mode, [string]$Commit, $Expected, [switch]$Clean)
    $config = $modes[$Mode]
    $build = $null
    for ($attempt = 1; $attempt -le 3; $attempt++) {
        $build = Wait-Build (Start-Build $config.BuildType -Clean:$Clean)
        if ($build.status -ne 'SUCCESS' -or (Get-BuildRevision $build) -eq $Commit) { break }
        Write-Output "Build $($build.id) used $(Get-BuildRevision $build), not $Commit; trying again"
        Start-Sleep -Seconds 5
    }
    $revision = Get-BuildRevision $build
    if ($build.status -ne 'SUCCESS') {
        Add-Result $Case $Mode $false "build $($build.id) $($build.status): $($build.statusText)"
        return
    }
    if ($revision -ne $Commit) {
        Add-Result $Case $Mode $false "build $($build.id) built $revision, expected $Commit"
        return
    }
    $diffs = Compare-Snapshot $Expected (Get-Snapshot $config.Dir)
    $known = $knownDiffs[$Mode]
    $new = @($diffs | Where-Object { -not $known.Contains($_) })
    $old = @($diffs | Where-Object { $known.Contains($_) })
    foreach ($d in $diffs) { [void]$known.Add($d) }
    $oldNote = if ($old.Count -gt 0) { " (still there from an earlier case: $($old -join '; '))" } else { '' }
    if ($new.Count -gt 0) {
        Add-Result $Case $Mode $false ("build $($build.id) at $Commit`: $($new.Count) differences: $(($new | Select-Object -First 5) -join '; ')$oldNote." +
            " Commit changes per dvt show: $($commitEvidence.Text)")
        return
    }
    Add-Result $Case $Mode $true "build $($build.id) at $Commit, $($Expected.Count - $old.Count) of $($Expected.Count) files match$oldNote"
}

# Makes a commit with $Change, then checks both checkout modes. A failure in $Change fails the case.
function Invoke-Case {
    param([string]$Case, [scriptblock]$Change, [switch]$Clean)
    Write-Output "=== $Case"
    try {
        & $Change
        $commit = New-Commit "Windows live test: $Case"
        $expected = Get-Snapshot $wc
        Save-CommitEvidence $commit
    } catch {
        foreach ($mode in $modes.Keys) { Add-Result $Case $mode $false "commit failed: $_" }
        return
    }
    foreach ($mode in $modes.Keys) {
        try {
            Test-Checkout $Case $mode $commit $expected -Clean:$Clean
        } catch {
            Add-Result $Case $mode $false "error: $_"
        }
    }
}

function Get-DownloadProcesses {
    @(Get-CimInstance Win32_Process -Filter "Name = 'dvt.exe'" |
            Where-Object { $_.CommandLine -match '\sdownload\s' })
}

# One line per process: ID, parent, start time and command line. dvt download has no token in it.
function Format-Processes {
    param($Processes)
    $lines = foreach ($p in $Processes) {
        $parent = Get-CimInstance Win32_Process -Filter "ProcessId = $($p.ParentProcessId)"
        $parentName = if ($parent) { $parent.Name } else { 'ended' }
        "pid $($p.ProcessId) (parent $($p.ParentProcessId) $parentName, started $($p.CreationDate.ToString('HH:mm:ss'))): $($p.CommandLine)"
    }
    $lines -join ' | '
}

# --- Setup ----------------------------------------------------------------------------------

Write-Output '=== Setup'
# Same form as the plugin: the token after '--', so it is never read as a flag.
if ($serverAddress) {
    Invoke-Dvt authenticate '--server' $serverAddress '--' $token | Out-Null
} else {
    Invoke-Dvt authenticate '--' $token | Out-Null
}
Invoke-Dvt clone $repoId $wc '--new-workspace' '--ref' $branch | Out-Null
Write-Elapsed 'Cloned the test repo' $start

$step = @'
if "%dvtest.prepare%"=="1" (
  echo read-only file> readonly.txt
  attrib +r readonly.txt
  mklink /J junction "%dvtest.junctionTarget%"
)
dir /s /b /a-d
'@ -replace "`r?`n", "`r`n"
Invoke-Tc -Method POST -Path '/app/rest/projects' -Body @{ id = 'DvLive'; name = 'DvLive'; parentProject = @{ locator = 'id:_Root' } } | Out-Null
$rootProperties = @(
    @{ name = 'repositoryId'; value = $repoId }
    @{ name = 'branchName'; value = $branch }
    @{ name = 'apiUrl'; value = $apiUrl }
    @{ name = 'dvExecutablePath'; value = 'dvt' }
)
if ($serverAddress) { $rootProperties += @{ name = 'serverAddress'; value = $serverAddress } }
Invoke-Tc -Method POST -Path '/app/rest/vcs-roots' -Body @{
    id = 'DvLive_Root'; name = 'DvLive_Root'; vcsName = 'diversion'; project = @{ id = 'DvLive' }
    properties = @{ property = $rootProperties }
} | Out-Null
Invoke-Tc -Method PUT -Path '/app/rest/vcs-roots/id:DvLive_Root/properties/secure:apiToken' -Body $token `
    -ContentType 'text/plain' -Accept 'text/plain' | Out-Null
foreach ($config in $modes.Values) {
    Invoke-Tc -Method POST -Path '/app/rest/buildTypes' -Body @{
        id = $config.BuildType; name = $config.BuildType; project = @{ id = 'DvLive' }
        settings = @{ property = @(
                @{ name = 'checkoutMode'; value = $config.CheckoutMode }
                @{ name = 'checkoutDirectory'; value = $config.Dir }
            )
        }
        parameters = @{ property = @(
                @{ name = 'dvtest.prepare'; value = '0' }
                @{ name = 'dvtest.junctionTarget'; value = $junctionTarget }
            )
        }
        'vcs-root-entries' = @{ 'vcs-root-entry' = @(@{ id = 'DvLive_Root'; 'vcs-root' = @{ id = 'DvLive_Root' } }) }
        steps = @{ step = @(@{ name = 'list'; type = 'simpleRunner'; properties = @{ property = @(
                            @{ name = 'script.content'; value = $step }
                            @{ name = 'use.custom.script'; value = 'true' }
                        )
                    }
                })
        }
    } | Out-Null
}
Write-Elapsed 'Made the TeamCity project, VCS root and build configurations' $start

# --- Cases ----------------------------------------------------------------------------------

Invoke-Case 'first checkout' -Clean {
    Write-TextFile 'run.txt' "run $env:GITHUB_RUN_ID $(Get-Date -Format o)"
    Write-TextFile 'readme.txt' 'readme'
    Write-TextFile 'src\main.c' 'int main() { return 0; }'
    Write-TextFile 'src\util\helper.h' '#define HELPER 1'
    Write-TextFile 'docs\guide.md' '# Guide'
    Write-TextFile 'A.txt' 'upper case name'
    Write-TextFile 'X.txt' 'content of X'
    Write-TextFile 'Y.txt' 'content of Y'
}

Invoke-Case 'add, modify, delete' {
    Write-TextFile 'src\new.c' 'void added() {}'
    Write-TextFile 'src\main.c' 'int main() { return 1; }'
    Remove-Item -LiteralPath (Join-Path $wc 'docs\guide.md')
}

Invoke-Case 'rename' {
    Move-WcFile 'src\util\helper.h' 'src\util\helpers.h'
    Move-WcFile 'readme.txt' 'docs\README.txt'
}

Invoke-Case 'swap two names' {
    Move-WcFile 'X.txt' 'swap.tmp'
    Move-WcFile 'Y.txt' 'X.txt'
    Move-WcFile 'swap.tmp' 'Y.txt'
}

Invoke-Case 'case-only rename' {
    Move-WcFile 'A.txt' 'a.txt'
}

Invoke-Case 'spaces and non-ASCII names' {
    $umlaut = "$([char]0x00DC)nic$([char]0x00F6)de"
    $cyrillic = -join @([char]0x0444, [char]0x0430, [char]0x0439, [char]0x043B)
    $japanese = -join @([char]0x65E5, [char]0x672C)
    $emoji = [char]::ConvertFromUtf32(0x1F600)
    Write-TextFile 'name with spaces\file with spaces.txt' 'spaces'
    Write-TextFile "$umlaut.txt" 'latin'
    Write-TextFile "$cyrillic\$japanese $emoji.txt" 'cyrillic, japanese and emoji'
}

Invoke-Case 'path longer than 260 characters' {
    $segment = 'segment-0123456789-abcdefghij-0123456789-abcdefghij'
    $relative = (@($segment) * 5 -join '\') + '\long-path-file.txt'
    Write-TextFile $relative "relative path length $($relative.Length)"
    Write-Output "Long path: $((Join-Path $wc $relative).Length) characters in the working copy"
}

# A build step puts a read-only file and a junction in the checkout dir. A clean checkout must
# remove both and must not delete what the junction points to.
Write-Output '=== clean checkout with a read-only file and a junction'
$case = 'clean checkout, read-only file and junction'
Push-Location $wc
$commit = ([regex]::Match((Invoke-Dvt status '--commit-id-only'), 'dv\.commit\.\d+')).Value
Pop-Location
$expected = Get-Snapshot $wc
foreach ($mode in $modes.Keys) {
    try {
        $config = $modes[$mode]
        $prepare = Wait-Build (Start-Build $config.BuildType -Parameters @{ 'dvtest.prepare' = '1' })
        $junction = Get-Item -LiteralPath (Join-Path $config.Dir 'junction') -Force -ErrorAction SilentlyContinue
        if ($prepare.status -ne 'SUCCESS' -or -not $junction -or $junction.LinkType -ne 'Junction') {
            Add-Result $case $mode $false "build $($prepare.id) did not make the junction: $($prepare.status) $($prepare.statusText)"
            continue
        }
        Test-Checkout $case $mode $commit $expected -Clean
        if (-not (Test-Path (Join-Path $junctionTarget 'keep.txt'))) {
            Add-Result $case $mode $false 'the clean checkout deleted a file in the junction target'
            Set-Content -Path (Join-Path $junctionTarget 'keep.txt') -Value 'must survive the clean checkout'
        }
    } catch {
        Add-Result $case $mode $false "error: $_"
    }
}

# Stops a build while dvt downloads a large commit. The dv process must stop, and the next build
# must make a complete checkout.
Write-Output "=== stop a build during a large download ($largeMb MB)"
$case = 'stop during a large download'
try {
    $buffer = [byte[]]::new(1MB)
    for ($i = 0; $i -lt $largeMb; $i++) {
        [System.Security.Cryptography.RandomNumberGenerator]::Fill($buffer)
        $path = Join-Path $wc ('large\file-{0:D4}.bin' -f $i)
        New-Item -ItemType Directory -Force -Path (Split-Path $path) | Out-Null
        [IO.File]::WriteAllBytes($path, $buffer)
    }
    $commit = New-Commit 'Windows live test: large commit'
    $expected = Get-Snapshot $wc
    Write-Elapsed "Committed $largeMb MB as $commit" $start
    foreach ($mode in $modes.Keys) {
        try {
            $config = $modes[$mode]
            $id = Start-Build $config.BuildType
            # Wait until the download runs: a dvt download process, or the agent's build log line.
            $seen = $null
            $dvtSeen = @{}
            $lastCheck = [datetime]::MinValue
            $deadline = (Get-Date).AddSeconds(300)
            while (-not $seen -and (Get-Date) -lt $deadline) {
                $dvt = @(Get-CimInstance Win32_Process -Filter "Name = 'dvt.exe'")
                foreach ($p in $dvt) { $dvtSeen["$($p.ProcessId)"] = "pid $($p.ProcessId): $($p.CommandLine)" }
                if (@($dvt | Where-Object { $_.CommandLine -match '\sdownload\s' }).Count -gt 0) { $seen = 'process'; break }
                if (((Get-Date) - $lastCheck).TotalSeconds -ge 2) {
                    $lastCheck = Get-Date
                    try {
                        if ("$(Invoke-Tc -Path "/httpAuth/downloadBuildLog.html?buildId=$id" -Accept 'text/plain')" -match 'Running: dvt download') {
                            $seen = 'build log'; break
                        }
                        if ((Get-Build $id).state -eq 'finished') { $seen = 'finished'; break }
                    } catch {
                        Write-Host "Could not read build $id`: $_"
                    }
                }
                Start-Sleep -Milliseconds 300
            }
            if ($seen -ne 'process' -and $seen -ne 'build log') {
                Wait-Build $id | Out-Null
                Add-Result $case $mode $false ("build $id ended before its dvt download was seen; raise DV_TEST_LARGE_MB." +
                    " dvt processes seen: $(if ($dvtSeen.Count) { $dvtSeen.Values -join ' | ' } else { 'none' })")
                continue
            }
            Write-Output "Saw the download of build $id through its $seen"
            Start-Sleep -Seconds 1
            Write-Output "Before the stop: $(Format-Processes (Get-DownloadProcesses))"
            Invoke-Tc -Method POST -Path "/app/rest/builds/id:$id" -Body @{ comment = 'stop test'; readdIntoQueue = $false } | Out-Null
            $stoppedAt = Get-Date
            $stopped = Wait-Build $id
            if ($stopped.status -eq 'SUCCESS') {
                Add-Result $case $mode $false "build $id finished before the stop; raise DV_TEST_LARGE_MB"
                continue
            }
            # A stopped build must stop its dv command. Wait long enough to tell a slow exit from a
            # process that nobody stopped, and log what is left.
            $left = @()
            $after = 0
            for ($wait = 0; $wait -lt 300; $wait += 2) {
                $left = @(Get-DownloadProcesses)
                if ($left.Count -eq 0) { break }
                if ($wait -eq 10) { Write-Output "10 s after the stop: $(Format-Processes $left)" }
                Start-Sleep -Seconds 2
            }
            $after = [int]((Get-Date) - $stoppedAt).TotalSeconds
            if ($left.Count -gt 0) {
                Add-Result $case $mode $false "dvt download still runs $after s after build $id was stopped: $(Format-Processes $left)"
                $left | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
            } elseif ($after -gt 15) {
                Add-Result $case $mode $false "dvt download ended only $after s after build $id was stopped (download finished on its own?)"
            } else {
                Write-Output "Stopped build $id ($($stopped.status)); dvt download ended within $after s"
            }
            Test-Checkout $case $mode $commit $expected
        } catch {
            Add-Result $case $mode $false "error: $_"
        }
    }
} catch {
    foreach ($mode in $modes.Keys) { Add-Result $case $mode $false "error: $_" }
}

# --- Report ---------------------------------------------------------------------------------

$summary = [System.Collections.Generic.List[string]]::new()
$summary.Add('### Diversion checkout on Windows')
$summary.Add('')
$summary.Add('| Case | ' + ($modes.Keys -join ' | ') + ' |')
$summary.Add('|---|' + (($modes.Keys | ForEach-Object { '---' }) -join '|') + '|')
foreach ($caseName in ($results | ForEach-Object Case | Select-Object -Unique)) {
    $cells = foreach ($mode in $modes.Keys) {
        $rows = @($results | Where-Object { $_.Case -eq $caseName -and $_.Mode -eq $mode })
        if ($rows.Count -eq 0) { 'not run' }
        elseif (@($rows | Where-Object { -not $_.Ok }).Count -gt 0) { 'FAIL' }
        else { 'pass' }
    }
    $summary.Add("| $caseName | $($cells -join ' | ') |")
}
$failures = @($results | Where-Object { -not $_.Ok })
if ($failures.Count -gt 0) {
    $summary.Add('')
    $summary.Add('**Failures:**')
    foreach ($f in $failures) { $summary.Add("- $($f.Case) ($($f.Mode)): $($f.Detail)") }
}
$seconds = [int]((Get-Date) - $start).TotalSeconds
$summary.Add('')
$summary.Add("Diversion tests took $seconds s.")
Add-Content -Path $env:GITHUB_STEP_SUMMARY -Value $summary
$summary | ForEach-Object { Write-Output $_ }

if ($failures.Count -gt 0) { exit 1 }
exit 0
