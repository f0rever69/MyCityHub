param(
    [string]$RedisHome = 'E:\Redis-x64-5.0.14.1'
)

$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot 'stop-cluster.ps1') -RedisHome $RedisHome
Start-Sleep -Seconds 2
& (Join-Path $PSScriptRoot 'start-cluster.ps1') -RedisHome $RedisHome
