# Redis Sentinel 本地集群

## 拓扑

| 角色 | 端口 |
|---|---:|
| Redis Master | 6379 |
| Redis Replica | 6380 |
| Redis Replica | 6381 |
| Sentinel | 26379 |
| Sentinel | 26380 |
| Sentinel | 26381 |

Sentinel 的 quorum 为 2，主节点连续 3 秒无响应后开始故障判定。

## 启动

先停止占用 6379 的旧 Redis，避免端口冲突。首次启动可以把现有 `dump.rdb` 复制到新主节点：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
  -File deploy/redis-sentinel/start-cluster.ps1 -SeedExistingData
```

查看拓扑：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
  -File deploy/redis-sentinel/status-cluster.ps1
```

重启会读取 Sentinel 已持久化的主节点配置。故障转移后如果当前主节点是 6380，重启脚本会继续以 6380 为主节点，不会错误地恢复成双主拓扑：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
  -File deploy/redis-sentinel/restart-cluster.ps1
```

停止集群：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
  -File deploy/redis-sentinel/stop-cluster.ps1
```

## 应用配置

Spring Data Redis：

```yaml
spring:
  redis:
    sentinel:
      master: mymaster
      nodes:
        - 127.0.0.1:26379
        - 127.0.0.1:26380
        - 127.0.0.1:26381
```

Redisson：

```yaml
redisson:
  mode: sentinel
  sentinel-master: mymaster
  sentinel-addresses: redis://127.0.0.1:26379,redis://127.0.0.1:26380,redis://127.0.0.1:26381
```

客户端连接的是 Sentinel，而不是固定 Redis 主节点。选主后客户端会重新发现新主节点，不需要修改配置或重启应用。

Sentinel 提供的是自动故障转移，不是强同步复制。主节点故障时，异步复制可能丢失最后少量尚未同步的写入；如果业务要求零数据丢失，需要结合业务重试、幂等和持久化策略。
