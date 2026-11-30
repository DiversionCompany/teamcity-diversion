# Downloads TeamCity, installs the plugin, starts the server and its bundled build agent, and checks
# that the server and the agent loaded the plugin. Writes TC_TOKEN (super user token) to GITHUB_ENV.

param(
    [Parameter(Mandatory)][string]$PluginZip
)

. "$PSScriptRoot/common.ps1"

# The plugin targets the TeamCity 2023.11 API, so the test runs the latest 2023.11 patch.
$TcVersion = '2023.11.5'
$TcSha256 = '17577656773d7720fe7aaf0528190f577f10e7cb28eb8a2f67117b3b8de652d4'

$start = Get-Date
$PluginZip = (Resolve-Path $PluginZip).Path

# --- Download and unpack --------------------------------------------------------------------
$archive = Join-Path $env:RUNNER_TEMP "TeamCity-$TcVersion.tar.gz"
& curl.exe -fsSL --retry 3 -o $archive "https://download.jetbrains.com/teamcity/TeamCity-$TcVersion.tar.gz"
if ($LASTEXITCODE -ne 0) { throw "Download of TeamCity failed" }
$hash = (Get-FileHash -Algorithm SHA256 $archive).Hash.ToLowerInvariant()
if ($hash -ne $TcSha256) { throw "TeamCity archive has SHA-256 $hash, expected $TcSha256" }
Write-Elapsed "Downloaded TeamCity $TcVersion" $start

New-Item -ItemType Directory -Force -Path $TcRoot | Out-Null
# Git's tar is on the PATH too, and it reads 'C:' as a remote host, so call the Windows one.
& "$env:SystemRoot\System32\tar.exe" -xzf $archive -C $TcRoot
if ($LASTEXITCODE -ne 0) { throw "Unpacking TeamCity failed" }
Remove-Item $archive
Write-Elapsed "Unpacked TeamCity" $start

New-Item -ItemType Directory -Force -Path (Join-Path $TcData 'plugins') | Out-Null
Copy-Item $PluginZip (Join-Path $TcData 'plugins')

# --- Server ---------------------------------------------------------------------------------
# The tar.gz has only shell scripts for the server, so start Tomcat the way catalina.sh does.
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
$tcBin = Join-Path $TcHome 'bin'
$tcLogs = Join-Path $TcHome 'logs'
$tcConf = (Join-Path $TcHome 'conf').Replace('\', '/')
New-Item -ItemType Directory -Force -Path $tcLogs, (Join-Path $TcHome 'temp') | Out-Null

$env:TEAMCITY_DATA_PATH = $TcData
$serverArgs = @(
    '--add-opens=jdk.management/com.sun.management.internal=ALL-UNNAMED'
    '--add-opens=java.base/java.lang=ALL-UNNAMED'
    '--add-opens=java.base/java.io=ALL-UNNAMED'
    '--add-opens=java.base/java.util=ALL-UNNAMED'
    '--add-opens=java.base/java.util.concurrent=ALL-UNNAMED'
    '--add-opens=java.rmi/sun.rmi.transport=ALL-UNNAMED'
    '-XX:+IgnoreUnrecognizedVMOptions'
    '-XX:ReservedCodeCacheSize=640M'
    "-Djava.util.logging.config.file=$tcConf/logging.properties"
    '-Djava.util.logging.manager=org.apache.juli.ClassLoaderLogManager'
    '-Xmx1500m'
    # Skips the first-start setup pages: the server makes an internal (HSQLDB) database itself.
    '-Dteamcity.startup.maintenance=false'
    '-Dteamcity.configuration.path=../conf/teamcity-startup.properties'
    "-Dlog4j2.configurationFile=file:$tcConf/teamcity-server-log4j.xml"
    "-Dteamcity_logs=$($tcLogs.Replace('\', '/'))"
    '-Djava.awt.headless=true'
    '-classpath'
    "$tcBin\bootstrap.jar;$tcBin\tomcat-juli.jar"
    "-Dcatalina.base=$TcHome"
    "-Dcatalina.home=$TcHome"
    "-Djava.io.tmpdir=$TcHome\temp"
    'org.apache.catalina.startup.Bootstrap'
    'start'
)
$server = Start-Process -FilePath $java -ArgumentList $serverArgs -WorkingDirectory $tcBin -PassThru `
    -RedirectStandardOutput (Join-Path $tcLogs 'catalina.out') -RedirectStandardError (Join-Path $tcLogs 'catalina.err')
Write-Output "Started the TeamCity server, process $($server.Id)"

$serverLog = Join-Path $tcLogs 'teamcity-server.log'
$state = @{ licenseAccepted = $false }
$token = Wait-Until -What 'TeamCity server REST API' -TimeoutSec 300 -IntervalSec 5 -Condition {
    if ($server.HasExited) { return 'exited' }
    if (-not $state.licenseAccepted) {
        # A new server waits until someone accepts the license agreement on its maintenance page.
        $page = Invoke-WebRequest -Uri "$TcUrl/mnt" -SessionVariable session -UseBasicParsing
        if ($page.Content -match 'acceptLicenseAgreement' -and $page.Content -match 'tc-csrf-token" content="([^"]+)"') {
            Invoke-WebRequest -Uri "$TcUrl/mnt/do/acceptLicenseAgreement" -Method Post -WebSession $session `
                -Headers @{ 'X-TC-CSRF-Token' = $Matches[1] } -UseBasicParsing | Out-Null
            $state.licenseAccepted = $true
            Write-Host 'Accepted the TeamCity license agreement'

        }
    }
    $line = Select-String -Path $serverLog -Pattern 'Super user authentication token: (\d+)' | Select-Object -Last 1
    if (-not $line) { return $null }
    $token = $line.Matches[0].Groups[1].Value
    $env:TC_TOKEN = $token
    # TEMP diagnostic: show what /app/rest/server answers.
    $basic = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes(":$token"))
    foreach ($path in '/app/rest/server', '/httpAuth/app/rest/server') {
        $r = Invoke-WebRequest -Uri "$TcUrl$path" -Headers @{ Authorization = "Basic $basic"; Accept = 'application/json' } `
            -SkipHttpErrorCheck -MaximumRedirection 0 -UseBasicParsing -ErrorAction SilentlyContinue
        $body = "$($r.Content)"
        Write-Host "DIAG $path -> $($r.StatusCode) $($r.Headers['Content-Type']) $($r.Headers['Location']) $($body.Substring(0, [Math]::Min(300, $body.Length)))"
    }
    $info = Invoke-Tc -Path '/app/rest/server'
    if ($info.PSObject.Properties['version']) { return $token }
}
if ($token -eq 'exited') { throw "The TeamCity server exited with code $($server.ExitCode)" }
$env:TC_TOKEN = $token
Write-Output "::add-mask::$env:TC_TOKEN"
Add-Content -Path $env:GITHUB_ENV -Value "TC_TOKEN=$env:TC_TOKEN"
$info = Invoke-Tc -Path '/app/rest/server'
Write-Elapsed "TeamCity server $($info.version) is up" $start

$plugin = (Invoke-Tc -Path '/app/rest/server/plugins').plugin | Where-Object { $_.name -eq 'diversion' }
if (-not $plugin) { throw "The server did not load the plugin 'diversion'" }
Write-Output "Server loaded the plugin: $($plugin.displayName) $($plugin.version)"

# A VCS root of type 'diversion' can only be made when the plugin registered its VCS support.
$checkProject = @{ id = 'Phase1Check'; name = 'Phase1Check'; parentProject = @{ locator = 'id:_Root' } }
Invoke-Tc -Method POST -Path '/app/rest/projects' -Body $checkProject | Out-Null
$root = Invoke-Tc -Method POST -Path '/app/rest/vcs-roots' -Body @{
    id = 'Phase1Check_Diversion'; name = 'Phase1Check_Diversion'; vcsName = 'diversion'
    project = @{ id = 'Phase1Check' }
    properties = @{ property = @(@{ name = 'repositoryId'; value = 'dv.repo.00000000-0000-0000-0000-000000000000' }) }
}
if ($root.vcsName -ne 'diversion') { throw "The server did not make a VCS root of type 'diversion'" }
# TEMP diagnostic: does REST refuse an unknown VCS type?
try {
    $bad = Invoke-Tc -Method POST -Path '/app/rest/vcs-roots' -Body @{ id = 'Phase1Check_Bad'; name = 'Phase1Check_Bad'; vcsName = 'nosuchvcs'; project = @{ id = 'Phase1Check' } }
    Write-Output "DIAG: REST accepted an unknown VCS type: $($bad.vcsName)"
} catch {
    Write-Output "DIAG: REST refused an unknown VCS type: $_"
}
Invoke-Tc -Method DELETE -Path '/app/rest/projects/id:Phase1Check' | Out-Null
Write-Output "Server has the 'diversion' VCS support"

# --- Agent ----------------------------------------------------------------------------------
$agentConf = Join-Path $TcAgentHome 'conf\buildAgent.properties'
Set-Content -Path $agentConf -Encoding ascii -Value @(
    "serverUrl=$TcUrl/"
    'name=windows-live'
    'workDir=../work'
    'tempDir=../temp'
    'systemDir=../system'
)
# Output goes to files: a child that holds this step's output pipe keeps the step from ending.
# WaitForExit, not -Wait: -Wait also waits for the agent that agent.bat starts.
$agentStart = Start-Process -FilePath 'cmd.exe' -ArgumentList '/c', 'agent.bat', 'start' -PassThru `
    -WorkingDirectory (Join-Path $TcAgentHome 'bin') -RedirectStandardOutput (Join-Path $tcLogs 'agent-start.out') `
    -RedirectStandardError (Join-Path $tcLogs 'agent-start.err')
$agentStart.WaitForExit()
if ($agentStart.ExitCode -ne 0) { throw "agent.bat start failed with code $($agentStart.ExitCode)" }

$agentFields = 'id,name,connected,authorized,enabled,uptodate'
$agent = Wait-Until -What 'the agent to register' -TimeoutSec 300 -IntervalSec 5 -Condition {
    (Invoke-Tc -Path "/app/rest/agents?locator=authorized:any,connected:true&fields=agent($agentFields)").agent |
        Where-Object { $_.name -eq 'windows-live' } | Select-Object -First 1
}
Write-Elapsed "Agent $($agent.name) (id $($agent.id)) connected" $start
Invoke-Tc -Method PUT -Path "/app/rest/agents/id:$($agent.id)/authorized" -Body 'true' `
    -ContentType 'text/plain' -Accept 'text/plain' | Out-Null

# After the first connection the agent downloads the plugins from the server and restarts.
$agent = Wait-Until -What 'the agent to be authorized and up to date' -TimeoutSec 600 -IntervalSec 5 -Condition {
    $a = Invoke-Tc -Path "/app/rest/agents/id:$($agent.id)?fields=$agentFields"
    if ($a.connected -and $a.authorized -and $a.uptodate) { $a }
}
$agentPlugin = Join-Path $TcAgentHome 'plugins\diversion\teamcity-plugin.xml'
if (-not (Test-Path $agentPlugin)) { throw "The agent has no Diversion plugin: $agentPlugin is missing" }
$agentJars = Get-ChildItem (Join-Path $TcAgentHome 'plugins\diversion\lib') -Filter '*.jar' | ForEach-Object Name
Write-Output "Agent has the plugin: $($agentJars -join ', ')"
Write-Elapsed "Agent $($agent.name) is connected, authorized and up to date" $start

Add-Content -Path $env:GITHUB_STEP_SUMMARY -Value @(
    '### TeamCity'
    "- Server $($info.version), plugin '$($plugin.name)' $($plugin.version) loaded"
    "- Agent '$($agent.name)' connected, authorized, up to date, with the agent part of the plugin"
)
exit 0
