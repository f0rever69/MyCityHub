param(
    [string]$CanalHome = 'E:\canal_deployer',
    [string]$JavaPath = 'D:\jdk17\bin\java.exe'
)

$ErrorActionPreference = 'Stop'
$canalConf = Join-Path $CanalHome 'conf\canal.properties'
$instanceConf = Join-Path $CanalHome 'conf\example\instance.properties'
$classpath = "$(Join-Path $CanalHome 'conf');$(Join-Path $CanalHome 'lib\*')"
$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$runtimeDir = Join-Path $projectRoot '.runtime\canal'
$pidPath = Join-Path $runtimeDir 'canal.pid'
$stdoutPath = Join-Path $runtimeDir 'canal.out.log'
$stderrPath = Join-Path $runtimeDir 'canal.err.log'

foreach ($path in @($canalConf, $instanceConf, $JavaPath)) {
    if (-not (Test-Path -LiteralPath $path)) {
        throw "Required Canal startup file not found: $path"
    }
}

if (Test-Path -LiteralPath $pidPath) {
    $existingPid = 0
    if ([int]::TryParse((Get-Content -Raw $pidPath), [ref]$existingPid) -and
        (Get-Process -Id $existingPid -ErrorAction SilentlyContinue)) {
        throw "Canal is already running with PID $existingPid."
    }
    Remove-Item -LiteralPath $pidPath -Force
}

New-Item -ItemType Directory -Force $runtimeDir | Out-Null
$javaArgs = @(
    '-Xms128m',
    '-Xmx512m',
    '-Djava.awt.headless=true',
    '-Djava.net.preferIPv4Stack=true',
    '-Dapplication.codeset=UTF-8',
    '-Dfile.encoding=UTF-8',
    "-Dlogback.configurationFile=$(Join-Path $CanalHome 'conf\logback.xml')",
    "-Dcanal.conf=$canalConf",
    '-classpath',
    $classpath,
    'com.alibaba.otter.canal.deployer.CanalLauncher'
)
$process = Start-Process -FilePath $JavaPath `
    -ArgumentList $javaArgs `
    -WorkingDirectory (Join-Path $CanalHome 'bin') `
    -WindowStyle Hidden `
    -RedirectStandardOutput $stdoutPath `
    -RedirectStandardError $stderrPath `
    -PassThru
$process.Id | Set-Content -Encoding ASCII $pidPath

for ($attempt = 0; $attempt -lt 60; $attempt++) {
    if (-not (Get-Process -Id $process.Id -ErrorAction SilentlyContinue)) {
        $tail = @()
        foreach ($logPath in @($stderrPath, $stdoutPath)) {
            if (Test-Path -LiteralPath $logPath) {
                $tail += Get-Content -Tail 40 $logPath
            }
        }
        throw "Canal exited during startup. Recent output:`n$($tail -join "`n")"
    }
    $listening = netstat -ano | Select-String 'LISTENING' | Select-String ':11111\s'
    if ($listening) {
        Write-Output "Canal is listening on 127.0.0.1:11111 (PID $($process.Id))."
        exit 0
    }
    Start-Sleep -Seconds 1
}

throw "Canal process $($process.Id) did not listen on port 11111. Check $stderrPath and $stdoutPath."
