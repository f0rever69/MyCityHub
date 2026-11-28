param(
    [string]$RedisHome = 'E:\Redis-x64-5.0.14.1'
)

$redisCli = Join-Path $RedisHome 'redis-cli.exe'
foreach ($port in 6379, 6380, 6381) {
    Write-Output "=== Redis $port ==="
    & $redisCli -p $port INFO replication |
        Select-String 'role:|master_host:|master_port:|master_link_status:|connected_slaves:'
}
foreach ($port in 26379, 26380, 26381) {
    Write-Output "=== Sentinel $port ==="
    & $redisCli -p $port SENTINEL get-master-addr-by-name mymaster
}
