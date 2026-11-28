param(
    [string]$RedisHome = 'E:\Redis-x64-5.0.14.1'
)

$redisCli = Join-Path $RedisHome 'redis-cli.exe'
& $redisCli -p 7000 CLUSTER INFO
& $redisCli -p 7000 CLUSTER NODES
