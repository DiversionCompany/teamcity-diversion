# Helpers that the live test scripts share. Dot-source this file.

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$TcRoot = 'C:\tc'
$TcHome = Join-Path $TcRoot 'TeamCity'
$TcData = Join-Path $TcRoot 'data'
$TcAgentHome = Join-Path $TcHome 'buildAgent'
$TcUrl = 'http://localhost:8111'

# Calls the TeamCity REST API as the super user. $Body may be a string or an object (sent as JSON).
function Invoke-Tc {
    param(
        [string]$Method = 'GET',
        [Parameter(Mandatory)][string]$Path,
        $Body = $null,
        [string]$ContentType = 'application/json',
        [string]$Accept = 'application/json'
    )
    $basic = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes(":$env:TC_TOKEN"))
    $request = @{
        Method  = $Method
        Uri     = "$TcUrl$Path"
        Headers = @{ Authorization = "Basic $basic"; Accept = $Accept }
    }
    if ($null -ne $Body) {
        if ($Body -isnot [string]) {
            $Body = $Body | ConvertTo-Json -Depth 20 -Compress
        }
        $request.Body = [Text.Encoding]::UTF8.GetBytes($Body)
        $request.ContentType = "$ContentType; charset=utf-8"
    }
    Invoke-RestMethod @request
}

# Runs $Condition until it returns a true value, and returns that value. Throws after $TimeoutSec.
function Wait-Until {
    param(
        [Parameter(Mandatory)][scriptblock]$Condition,
        [Parameter(Mandatory)][string]$What,
        [int]$TimeoutSec = 300,
        [int]$IntervalSec = 3
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    $lastError = 'none'
    while ($true) {
        $result = $null
        try {
            $result = & $Condition
        } catch {
            $lastError = $_.ToString()
        }
        if ($result) {
            return $result
        }
        if ((Get-Date) -gt $deadline) {
            throw "Timed out after $TimeoutSec s: $What. Last error: $lastError"
        }
        Start-Sleep -Seconds $IntervalSec
    }
}

function Write-Elapsed {
    param([Parameter(Mandatory)][string]$Message, [Parameter(Mandatory)][datetime]$Since)
    $seconds = [int]((Get-Date) - $Since).TotalSeconds
    Write-Output "$Message ($seconds s)"
}
