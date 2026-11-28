-- 1.参数列表
--1.1.优惠券id
local voucherId=ARGV[1]
--1.2.用户id
local userId=ARGV[2]
--1.3.订单id
local orderId=ARGV[3]
--1.4.当前时间戳，毫秒
local now=tonumber(ARGV[4])
--1.5.是否异步派发到后台订单队列
local asyncDispatch=ARGV[5]
--1.6.秒杀请求幂等ID
local requestId=ARGV[6]

-- 2.数据key，全部使用同一个 {seckill} Hash Tag
local stockKey=KEYS[1]
local orderKey=KEYS[2]
local beginKey=KEYS[3]
local endKey=KEYS[4]
local requestKey=KEYS[5]
local orderQueueKey=KEYS[6]

-- 3.脚本业务
--3.0.同一个 requestId 直接返回上一次生成的订单号
local existedOrderId=redis.call('get',requestKey)
if existedOrderId then
    return existedOrderId
end

--3.1.判断秒杀活动是否已初始化
local beginTime = tonumber(redis.call('get', beginKey))
local endTime = tonumber(redis.call('get', endKey))
local stock = tonumber(redis.call('get', stockKey))
if stock == nil or beginTime == nil or endTime == nil then
    return '-1'
end

--3.2.判断秒杀时间
if now < beginTime then
    return '-4'
end
if now > endTime then
    return '-5'
end

--3.3.判断库存是否充足
if (stock<= 0) then
    return '-6'
end
--3.4.判断用户是否下单
if(redis.call('sismember',orderKey,userId)==1) then
    return '-3'
end
-- 3.5.扣库存
redis.call('incrby',stockKey,-1)
-- 3.6.记录已购用户
redis.call('sadd',orderKey,userId)

-- 3.7.异步模式下，库存预扣与订单入队必须原子完成
if asyncDispatch=='1' then
    local queueType=redis.call('type',orderQueueKey).ok
    if queueType~='none' and queueType~='list' then
        return '-2'
    end
    redis.call('lpush',orderQueueKey,orderId .. ':' .. userId .. ':' .. voucherId)
end

--3.8.记录 requestId -> orderId，支持故障期间安全重试
redis.call('set',requestKey,orderId,'EX',86400)
return orderId
