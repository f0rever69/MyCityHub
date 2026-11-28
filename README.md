# MyCityHub 本地生活服务平台

MyCityHub 是一个类“大众点评”的本地生活服务后端项目，围绕商铺查询、优惠券秒杀、探店笔记、点赞关注和 Feed 流等典型本地生活场景展开。项目重点不在 CRUD，而在高并发秒杀、Redis 缓存治理、消息队列削峰和社交关系数据结构设计。

## 技术栈

| 分类 | 技术 |
| --- | --- |
| 基础框架 | Spring Boot 2.7.18, Java 17 |
| Web 与持久化 | Spring MVC, MyBatis-Plus, MySQL |
| 缓存与分布式能力 | Redis Cluster, Spring Data Redis, Redisson |
| 数据同步 | Canal, MySQL Binlog |
| 消息队列 | RocketMQ |
| 工具库 | Hutool, Lombok |

## 核心功能

- 用户登录：手机号验证码登录，登录态写入 Redis Hash，拦截器完成登录校验与 Token 续期。
- 商铺查询：商铺详情缓存、商铺分类缓存、按类型分页查询、Redis GEO 附近商铺查询。
- 缓存同步：Canal 监听 `tb_shop` Binlog，数据库变更后自动刷新逻辑过期缓存或写入删除空值。
- 优惠券秒杀：Redis Lua 原子校验库存与一人一单，RocketMQ 异步下单，MySQL 最终落库。
- 探店笔记：发布笔记、热门笔记、点赞/取消点赞、点赞 TopN。
- 关注关系：关注/取关、共同关注、关注 Feed 流推送。
- 用户签到：Redis Bitmap 记录签到并计算连续签到天数。

## 项目结构

```text
src
└── main
    ├── java/com/hmdp
    │   ├── config          # MVC、MyBatis、Redisson、RocketMQ 常量、异常处理
    │   ├── controller      # REST API
    │   ├── dto             # 接口 DTO
    │   ├── entity          # 数据库实体
    │   ├── interceptor     # 登录校验与 Token 刷新
    │   ├── listener        # RocketMQ 消费者
    │   ├── mapper          # MyBatis-Plus Mapper
    │   ├── service         # Service 接口
    │   ├── service/impl    # 业务实现
    │   ├── task            # 秒杀消息补偿与对账重发
    │   └── utils           # Redis、缓存、ID、锁、正则等工具
    └── resources
        ├── application.yaml
        ├── db/hmdp.sql
        ├── mapper/VoucherMapper.xml
        ├── seckill.lua
        ├── seckill_rollback.lua
        └── unLock.lua
```

## 秒杀链路

秒杀接口的目标是把高并发下单请求尽量拦在 Redis 内存层，避免 MySQL 直接承受瞬时写入压力。

```text
用户请求
  -> 登录拦截器校验用户
  -> Redis Lua 原子执行活动时间、库存和一人一单校验
  -> Redis 预扣库存并记录已购用户
  -> 生成订单 ID
  -> Lua 原子写入 Redis 持久化订单派发队列
  -> 立即返回订单 ID
  -> 后台派发线程写秒杀订单消息补偿表
  -> 后台派发线程发送 RocketMQ 消息
  -> RocketMQ Consumer 异步创建订单并扣减 MySQL 库存
  -> 消费成功后标记消息已完成
```

关键点：

- 库存 Key：`seckill:stock:{voucherId}`。
- 活动时间 Key：`seckill:begin:{voucherId}`、`seckill:end:{voucherId}`。
- 已购用户集合：`seckill:order:{voucherId}`。
- 订单派发队列：`seckill:order:queue`；处理中队列：`seckill:order:processing:{workerId}`。
- Lua 脚本保证活动时间判断、库存判断、重复下单判断、扣库存、记录用户和订单入队这几个动作在 Redis 中原子执行。
- RocketMQ Topic：`seckill-order-topic`，Tag：`seckill`。
- `tb_voucher_order` 对 `user_id + voucher_id` 建唯一索引，消费端重复消费时依靠数据库唯一约束兜底。
- `tb_seckill_order_message` 作为秒杀消息 outbox，记录待发送、已发送、已消费和死信状态。
- 后台派发线程使用 `BRPOPLPUSH` 将任务移动到独立 processing 队列；应用重启后会先恢复未完成任务。
- 定时任务会重发发送失败消息，并对已发送但长时间未消费的消息做对账补发。
- Outbox 写入失败时任务会重新入队；MQ 发送失败时由 Outbox 重试任务继续补偿。

## Redis 设计

| 场景 | 数据结构 | Key 示例 | 说明 |
| --- | --- | --- | --- |
| 登录验证码 | String | `login:code:{phone}` | 短 TTL 保存验证码 |
| 登录用户 | Hash | `login:token:{token}` | Token 对应 UserDTO |
| 商铺缓存 | String(JSON) | `cache:shop:{id}` | 支持缓存空值与逻辑过期 |
| 秒杀库存 | String | `seckill:stock:{voucherId}` | Lua 中原子扣减 |
| 秒杀时间 | String | `seckill:begin:{voucherId}` / `seckill:end:{voucherId}` | Lua 中校验活动窗口 |
| 秒杀已购用户 | Set | `seckill:order:{voucherId}` | 判断一人一单 |
| 秒杀派发队列 | List | `seckill:order:queue` | 持久化异步派发任务 |
| 秒杀处理中队列 | List | `seckill:order:processing:{workerId}` | 防止 worker 异常时任务丢失 |
| 博客点赞 | ZSet | `blog:liked:{blogId}` | score 为点赞时间 |
| 关注关系 | Set | `follows:{userId}` | 共同关注取交集 |
| Feed 流 | ZSet | `feed:{userId}` | score 为发布时间 |
| 附近商铺 | GEO | `shop:geo:{typeId}` | 按距离查询商铺 |
| 用户签到 | Bitmap | `sign:{userId}:yyyyMM` | 计算连续签到天数 |
| 商铺分类 | List | `shop_type:` | 按排序缓存分类列表 |

## 缓存策略

项目中围绕商铺查询实现了几类常见缓存治理方案：

- 缓存穿透：数据库不存在的数据写入短 TTL 空值，避免恶意 ID 直接打穿到数据库。
- 缓存击穿：热点数据使用逻辑过期，过期后通过 Redisson `RLock` 只允许一个线程重建缓存，其余请求返回旧数据。
- 商铺详情组合使用空值与逻辑过期：空字符串直接表示数据不存在；正常数据携带逻辑过期时间，异步重建期间返回旧值。
- 缓存一致性：商铺更新先写数据库，再删除 Redis 缓存。

## Canal 商铺缓存同步

Canal 集成默认关闭，未部署 Canal Server 时不影响应用启动。监听器只订阅 `dingping.tb_shop`：

- `INSERT/UPDATE`：按主键查询数据库最新记录，写入逻辑过期缓存。
- `DELETE`：再次确认数据库状态，记录不存在时写入 2 分钟空值，避免重复穿透。
- 主键发生变化：同时刷新旧 ID 和新 ID。
- 一个批次处理成功后执行 ACK；处理异常时执行 rollback 并重连。

MySQL 和 Canal Server 需要开启行模式 Binlog：

```ini
# MySQL
log-bin=mysql-bin
binlog-format=ROW
server-id=1
```

```properties
# canal/conf/example/instance.properties
canal.instance.master.address=127.0.0.1:3306
canal.instance.dbUsername=canal
canal.instance.dbPassword=canal
canal.instance.filter.regex=dingping\\.tb_shop
```

启动 Canal Server 后，在应用配置中开启：

```yaml
canal:
  enabled: true
  host: 127.0.0.1
  port: 11111
  destination: example
  username: canal
  password: canal
  filter: 'dingping\\.tb_shop'
```

部署步骤见 [Canal 配置说明](canal/README.md)。

## Redisson 分布式锁

Redisson 用于需要跨线程、跨实例协调的任务：

- 商铺逻辑过期后的异步缓存重建，使用 `lock:shop:{id}` 防止并发回源。
- Outbox 发送失败重试和未消费消息对账任务，使用独立任务锁保证同一时刻只有一个应用实例执行。
- 秒杀主链路不使用 Redisson 锁，继续通过 Redis Lua 原子完成库存校验、一人一单、预扣和订单入队。

客户端配置支持地址、密码、数据库和连接池设置：

```yaml
redisson:
  enabled: true
  mode: cluster
  cluster-addresses: redis://127.0.0.1:7000,redis://127.0.0.1:7001,redis://127.0.0.1:7002,redis://127.0.0.1:7003,redis://127.0.0.1:7004,redis://127.0.0.1:7005
  database: 0
  connection-minimum-idle-size: 4
  connection-pool-size: 16
```

## Redis Cluster 高可用

当前运行的是 3 主 3 从 Redis Cluster：

- Master：7000、7001、7002
- Replica：7003、7004、7005
- 16384 个 Slot 全部分配
- `cluster-node-timeout=1000ms`
- AOF 使用 `everysec`
- Spring Data Redis 与 Redisson 均配置全部 6 个节点作为发现种子

秒杀相关 Key 统一使用 `{seckill}` Hash Tag，保证 Lua 操作的所有 Key 位于同一个 Slot。请求必须携带 `X-Request-Id`；Lua 保存 requestId 到 orderId 的映射，故障期间重试会返回同一订单。

启动和管理脚本见 [Redis Cluster 部署说明](deploy/redis-cluster/README.md)。

## 主要接口

| 模块 | 接口 |
| --- | --- |
| 用户 | `POST /user/code`, `POST /user/login`, `GET /user/me`, `POST /user/sign`, `GET /user/sign/count` |
| 商铺 | `GET /shop/{id}`, `PUT /shop`, `GET /shop/of/type`, `GET /shop/of/name` |
| 分类 | `GET /shop-type/list` |
| 博客 | `POST /blog`, `GET /blog/hot`, `GET /blog/{id}`, `PUT /blog/like/{id}`, `GET /blog/of/follow` |
| 关注 | `PUT /follow/{id}/{isFollow}`, `GET /follow/or/not/{id}`, `GET /follow/common/{id}` |
| 优惠券 | `POST /voucher`, `POST /voucher/seckill`, `GET /voucher/list/{shopId}` |
| 秒杀 | `POST /voucher-order/seckill/{id}` |

## 本地运行

### 依赖服务

本地需要准备：

- JDK 17
- Maven 3.6+
- MySQL 8.x
- Redis
- Redis Cluster（3 主 3 从）
- RocketMQ NameServer 和 Broker
- Canal Server（仅在 `canal.enabled=true` 时需要）

默认连接配置见 `src/main/resources/application.yaml`：

```yaml
server:
  port: 8081

spring:
  datasource:
    url: jdbc:mysql://127.0.0.1:3306/dingping?useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true
    username: root
    password: root
  redis:
    cluster:
      nodes:
        - 127.0.0.1:7000
        - 127.0.0.1:7001
        - 127.0.0.1:7002
        - 127.0.0.1:7003
        - 127.0.0.1:7004
        - 127.0.0.1:7005

rocketmq:
  name-server: 127.0.0.1:9876
  producer:
    group: hmdp-seckill-producer
```

### 初始化

1. 创建 MySQL 数据库 `dingping`。
2. 执行 `src/main/resources/db/hmdp.sql` 初始化表结构、商铺、分类和优惠券样例数据。
3. 启动 Redis。
4. 启动 RocketMQ，并确保 `seckill-order-topic` 可用；如果 Broker 开启自动创建 Topic，可由发送端自动创建。
5. 启动应用：

```bash
mvn spring-boot:run
```

如果只验证商铺、用户等非秒杀接口，暂时没有启动 RocketMQ，可以跳过秒杀消费者：

```bash
mvn spring-boot:run "-Dspring-boot.run.arguments=--rocketmq.enabled=false --spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration"
```

该命令会跳过秒杀消费者与补偿任务，并排除 RocketMQ 生产者自动配置；此模式下不要调用秒杀接口。

如果 Redis 也未启动，可在只做 Web 容器/数据库接口验证时同时关闭 Redisson：

```bash
mvn spring-boot:run "-Dspring-boot.run.arguments=--rocketmq.enabled=false --redisson.enabled=false --spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration"
```

关闭 Redisson 不会关闭 Spring Data Redis，商铺缓存、登录等接口仍然需要 Redis。

### Java 17 验证与打包

```powershell
mvn -DskipTests package
java -jar target/hm-dianping-0.0.1-SNAPSHOT.jar --rocketmq.enabled=false --spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration
```

应用端口为 `8081`，可访问 `http://127.0.0.1:8081/shop/1`、`http://127.0.0.1:8081/shop-type/list` 验证。
## 简历可强调的技术点

- 使用 Redis Lua 将活动时间、库存、一人一单校验和库存扣减前置到内存层，降低 MySQL 在秒杀场景下的瞬时压力。
- 使用 RocketMQ 异步削峰，将请求线程与数据库写入解耦，提升接口响应速度。
- 引入秒杀消息 outbox 和定时补偿任务，处理 MQ 发送失败、消息长时间未消费和服务异常导致的最终一致性问题。
- 设计缓存空值、逻辑过期和互斥重建机制，解决缓存穿透和热点 Key 击穿问题。
- 使用 Redis ZSet 实现点赞排行榜和关注 Feed 流滚动分页。
- 使用 Redis GEO 实现附近商铺查询。
- 使用 Redis Bitmap 实现低成本签到统计。

## 后续改进计划

- 补充 JMeter 压测报告，量化 Redis Lua 和 RocketMQ 异步化前后的吞吐与延迟变化。
- 接入 Actuator、Prometheus 和 Grafana，补充缓存命中率、秒杀成功率、MQ 消费延迟等指标。
- 将秒杀补偿表中的死信状态接入告警，支持人工审核和重放。
