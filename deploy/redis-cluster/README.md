# Redis Cluster 本地环境

## 拓扑

- Master：7000、7001、7002
- Replica：7003、7004、7005
- Slot 总数：16384
- `cluster-node-timeout`：1000ms
- `cluster-require-full-coverage`：no
- AOF：`everysec`

秒杀相关 Key 使用 `{seckill}` Hash Tag 固定在同一个 Slot：

```text
seckill:{seckill}:stock:{voucherId}
seckill:{seckill}:users:{voucherId}
seckill:{seckill}:begin:{voucherId}
seckill:{seckill}:end:{voucherId}
seckill:{seckill}:request:{voucherId}:{requestId}
seckill:{seckill}:queue
seckill:{seckill}:processing:{workerId}
```

## 启动

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
  -File deploy/redis-cluster/start-cluster.ps1
```

状态检查：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
  -File deploy/redis-cluster/status-cluster.ps1
```

重启和停止：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass `
  -File deploy/redis-cluster/restart-cluster.ps1

powershell -NoProfile -ExecutionPolicy Bypass `
  -File deploy/redis-cluster/stop-cluster.ps1
```

## 客户端

Spring Data Redis 使用 7000–7005 作为发现种子，开启自适应拓扑刷新；Redisson 使用 Cluster 模式，并负责秒杀 Lua、Token 读取和全局 ID 生成等热路径操作。
