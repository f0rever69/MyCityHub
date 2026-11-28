param(
    [string]$RedisHome = 'E:\Redis-x64-5.0.14.1'
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$runtime = Join-Path $root '.runtime\redis-cluster'
$template = Join-Path $PSScriptRoot 'templates\redis-cluster.conf'
$redisServer = Join-Path $RedisHome 'redis-server.exe'
$redisCli = Join-Path $RedisHome 'redis-cli.exe'
if (-not (Test-Path $redisServer)) {
    throw "Redis server not found: $redisServer"
}

function Test-PortListening {
    param([int]$Port)
    return [bool](netstat -ano | Select-String 'LISTENING' | Select-String ":$Port\s")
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

New-Item -ItemType Directory -Force $runtime | Out-Null
$ports = 7000..7005
foreach ($port in $ports) {
    if (Test-PortListening -Port $port) {
        throw "Port $port is already in use. Run stop-cluster.ps1 before starting."
    }
    $dataDir = Join-Path $runtime ("data-$port")
    New-Item -ItemType Directory -Force $dataDir | Out-Null
    $configPath = Join-Path $runtime ("redis-$port.conf")
    $content = Get-Content -Raw -Encoding UTF8 $template
    $content = $content.Replace('{{PORT}}', [string]$port)
    $content = $content.Replace('{{DATA_DIR}}', ($dataDir -replace '\\', '/'))
    $content = $content.Replace('{{LOG_FILE}}', ((Join-Path $runtime "redis-$port.log") -replace '\\', '/'))
    [System.IO.File]::WriteAllText(
        $configPath,
        $content,
        [System.Text.UTF8Encoding]::new($false)
    )

    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $redisServer
    $psi.Arguments = "`"$configPath`""
    $psi.WorkingDirectory = $runtime
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $process = [System.Diagnostics.Process]::Start($psi)
    $process.Id | Set-Content -Encoding ASCII (Join-Path $runtime "redis-$port.pid")
    Wait-ForRedis -Port $port
}

$clusterInfo = & $redisCli -p 7000 CLUSTER INFO
$needsCreate = -not ($clusterInfo | Select-String 'cluster_state:ok')
if ($needsCreate) {
    $createOutput = & $redisCli --cluster create `
        127.0.0.1:7000 127.0.0.1:7001 127.0.0.1:7002 `
        127.0.0.1:7003 127.0.0.1:7004 127.0.0.1:7005 `
        --cluster-replicas 1 --cluster-yes 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "Redis Cluster creation failed: $createOutput"
    }
}

for ($attempt = 0; $attempt -lt 100; $attempt++) {
    $state = & $redisCli -p 7000 CLUSTER INFO
    if ($state | Select-String 'cluster_state:ok') {
        Write-Output "Redis Cluster is ready: 127.0.0.1:7000-7005"
        exit 0
    }
    Start-Sleep -Milliseconds 200
}
throw "Redis Cluster did not reach cluster_state:ok"
