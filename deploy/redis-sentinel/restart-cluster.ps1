param(
    [string]$RedisHome = 'E:\Redis-x64-5.0.14.1',
    [switch]$SeedExistingData
)

$ErrorActionPreference = 'Stop'
$stopScript = Join-Path $PSScriptRoot 'stop-cluster.ps1'
$startScript = Join-Path $PSScriptRoot 'start-cluster.ps1'

& $stopScript -RedisHome $RedisHome
Start-Sleep -Seconds 2

if ($SeedExistingData) {
    & $startScript -RedisHome $RedisHome -SeedExistingData
} else {
    & $startScript -RedisHome $RedisHome
}
