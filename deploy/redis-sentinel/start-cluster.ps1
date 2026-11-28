param(
    [string]$RedisHome = 'E:\Redis-x64-5.0.14.1',
    [switch]$SeedExistingData
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$runtime = Join-Path $root '.runtime\redis-sentinel'
$templateDir = Join-Path $PSScriptRoot 'templates'
$redisServer = Join-Path $RedisHome 'redis-server.exe'
$redisCli = Join-Path $RedisHome 'redis-cli.exe'
if (-not (Test-Path $redisServer)) {
    throw "Redis server not found: $redisServer"
}

function Expand-Config {
    param(
        [string]$Template,
        [string]$Target,
        [hashtable]$Values
    )
    $content = Get-Content -Raw -Encoding UTF8 $Template
    foreach ($entry in $Values.GetEnumerator()) {
        $content = $content.Replace($entry.Key, [string]$entry.Value)
    }
    [System.IO.File]::WriteAllText(
        $Target,
        $content,
        [System.Text.UTF8Encoding]::new($false)
    )
}

function Start-RedisNode {
    param(
        [string]$Name,
        [string]$ConfigPath
    )
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $redisServer
    $psi.Arguments = "`"$ConfigPath`""
    $psi.WorkingDirectory = $runtime
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $process = [System.Diagnostics.Process]::Start($psi)
    $process.Id | Set-Content -Encoding ASCII (Join-Path $runtime "$Name.pid")
}

function Wait-ForRedis {
    param([int]$Port)
    for ($attempt = 0; $attempt -lt 50; $attempt++) {
        $savedErrorAction = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        $pong = & $redisCli -p $Port PING 2>$null
        $ErrorActionPreference = $savedErrorAction
        if ($pong -eq 'PONG') {
            return
        }
        Start-Sleep -Milliseconds 200
    }
    throw "Redis node on port $Port did not become ready."
}

function Test-PortListening {
    param([int]$Port)
    return [bool](netstat -ano | Select-String 'LISTENING' | Select-String ":$Port\s")
}

New-Item -ItemType Directory -Force $runtime | Out-Null
$rootPath = $root -replace '\\', '/'
foreach ($port in 6379, 6380, 6381, 26379, 26380, 26381) {
    if (Test-PortListening -Port $port) {
        throw "Port $port is already in use. Run stop-cluster.ps1 before starting the cluster."
    }
}

$masterPort = 6379
$sentinelConfig = Join-Path $runtime 'sentinel-26379.conf'
if (Test-Path $sentinelConfig) {
    $monitorLine = Get-Content -Encoding UTF8 $sentinelConfig |
        Select-String '^sentinel monitor mymaster 127\.0\.0\.1 (\d+) 2$' |
        Select-Object -Last 1
    if ($monitorLine -and $monitorLine.Matches.Count -gt 0) {
        $masterPort = [int]$monitorLine.Matches[0].Groups[1].Value
    }
}

$nodes = foreach ($port in 6379, 6380, 6381) {
    [pscustomobject]@{
        Name = "redis-$port"
        Port = $port
        Template = if ($port -eq $masterPort) { 'redis-master.conf' } else { 'redis-replica.conf' }
        Priority = if ($port -eq 6381) { 200 } else { 100 }
    }
}

foreach ($node in $nodes) {
    $dataDir = Join-Path $runtime ("data-" + $node.Port)
    New-Item -ItemType Directory -Force $dataDir | Out-Null
    $configPath = Join-Path $runtime ($node.Name + '.conf')
    $logFile = Join-Path $runtime ($node.Name + '.log')
    Expand-Config `
        -Template (Join-Path $templateDir $node.Template) `
        -Target $configPath `
        -Values @{
            '{{PORT}}' = $node.Port
            '{{DATA_DIR}}' = ($dataDir -replace '\\', '/')
            '{{LOG_FILE}}' = ($logFile -replace '\\', '/')
            '{{PRIORITY}}' = $node.Priority
            '{{MASTER_PORT}}' = $masterPort
        }
}

if ($SeedExistingData) {
    $seed = Join-Path $RedisHome 'dump.rdb'
    $masterDump = Join-Path $runtime ("data-" + $masterPort + '\dump.rdb')
    if ((Test-Path $seed) -and -not (Test-Path $masterDump)) {
        Copy-Item -LiteralPath $seed -Destination $masterDump
    }
}

foreach ($node in $nodes) {
    Start-RedisNode -Name $node.Name -ConfigPath (Join-Path $runtime ($node.Name + '.conf'))
    Wait-ForRedis -Port $node.Port
}

for ($port = 26379; $port -le 26381; $port++) {
    $sentinelDir = Join-Path $runtime ("sentinel-" + $port)
    New-Item -ItemType Directory -Force $sentinelDir | Out-Null
    $configPath = Join-Path $runtime ("sentinel-$port.conf")
    $logFile = Join-Path $runtime ("sentinel-$port.log")
    if (-not (Test-Path $configPath)) {
        Expand-Config `
            -Template (Join-Path $templateDir 'sentinel.conf') `
            -Target $configPath `
            -Values @{
                '{{PORT}}' = $port
                '{{DATA_DIR}}' = ($sentinelDir -replace '\\', '/')
                '{{LOG_FILE}}' = ($logFile -replace '\\', '/')
            }
    }
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $redisServer
    $psi.Arguments = "`"$configPath`" --sentinel"
    $psi.WorkingDirectory = $runtime
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $process = [System.Diagnostics.Process]::Start($psi)
    $process.Id | Set-Content -Encoding ASCII (Join-Path $runtime "sentinel-$port.pid")
    Wait-ForRedis -Port $port
}

Write-Output "Redis Sentinel cluster started under $runtime (master port: $masterPort)"
