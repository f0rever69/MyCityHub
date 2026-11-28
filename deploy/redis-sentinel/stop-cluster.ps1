param(
    [string]$RedisHome = 'E:\Redis-x64-5.0.14.1'
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$runtime = Join-Path $root '.runtime\redis-sentinel'
$redisCli = Join-Path $RedisHome 'redis-cli.exe'

foreach ($port in 26379, 26380, 26381, 6381, 6380, 6379) {
    $savedErrorAction = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & $redisCli -p $port SHUTDOWN NOSAVE 2>$null | Out-Null
    $ErrorActionPreference = $savedErrorAction
}
Start-Sleep -Seconds 1

Get-ChildItem -LiteralPath $runtime -Filter '*.pid' -ErrorAction SilentlyContinue |
    ForEach-Object {
        $processId = [int](Get-Content -Raw -Encoding ASCII $_.FullName)
        $process = Get-Process -Id $processId -ErrorAction SilentlyContinue
        if ($process -and $process.ProcessName -eq 'redis-server') {
            Stop-Process -Id $processId -Force
        }
        Remove-Item -LiteralPath $_.FullName -Force
    }
