package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.impl.SeckillOrderPersistenceService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.util.StreamUtils;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    @Resource
    private SeckillOrderPersistenceService seckillOrderPersistenceService;

    @Autowired(required = false)
    private RocketMQTemplate rocketMQTemplate;

    @Autowired(required = false)
    private RedissonClient redissonClient;

    @Value("${rocketmq.enabled:true}")
    private boolean rocketMqEnabled = true;

    @Value("${seckill.async-enabled:true}")
    private boolean asyncEnabled = true;

    @Value("${seckill.redis-retry.max-attempts:8}")
    private int redisMaxAttempts = 8;

    @Value("${seckill.redis-retry.initial-backoff-ms:100}")
    private long redisInitialBackoffMs = 100;

    @Resource
    private RedisIdWorker redisIdWorker;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    private static final Pattern REQUEST_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final String SECKILL_SCRIPT_TEXT;
    private static final DefaultRedisScript<String> SECKILL_SCRIPT;
    private static final DefaultRedisScript<Long> SECKILL_ROLLBACK_SCRIPT;
    static {
        try {
            SECKILL_SCRIPT_TEXT = StreamUtils.copyToString(
                    new ClassPathResource("seckill.lua").getInputStream(),
                    StandardCharsets.UTF_8
            );
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(String.class);

        SECKILL_ROLLBACK_SCRIPT = new DefaultRedisScript<>();
        SECKILL_ROLLBACK_SCRIPT.setLocation(new ClassPathResource("seckill_rollback.lua"));
        SECKILL_ROLLBACK_SCRIPT.setResultType(Long.class);
    }

    @Override
    public Result seckillVoucher(Long voucherId, String requestId) {
        // Disabled mode must not reserve Redis stock or create pending messages.
        if (asyncEnabled && (!rocketMqEnabled || rocketMQTemplate == null)) {
            return Result.fail("秒杀服务未启用");
        }
        String normalizedRequestId = normalizeRequestId(requestId);
        if (normalizedRequestId == null) {
            return Result.fail("请求ID格式错误");
        }
        Long userId = UserHolder.getUser().getId();
        long orderId = redisIdWorker.nextId("order");

        String result = executeSeckillScript(
                voucherId,
                userId,
                orderId,
                normalizedRequestId
        );

        if (result == null) {
            return Result.fail("秒杀失败");
        }
        if (result.startsWith("-")) {
            return Result.fail(seckillFailMessage(result));
        }
        Long effectiveOrderId = Long.valueOf(result);
        boolean replayedRequest = effectiveOrderId.longValue() != orderId;
        if (asyncEnabled && replayedRequest) {
            // 异步模式中，订单已由第一次请求原子写入派发队列
            return Result.ok(effectiveOrderId);
        }

        VoucherOrder order = new VoucherOrder();
        order.setId(effectiveOrderId);
        order.setUserId(userId);
        order.setVoucherId(voucherId);

        if (!asyncEnabled) {
            try {
                seckillOrderPersistenceService.createVoucherOrderSynchronously(order);
                return Result.ok(effectiveOrderId);
            } catch (Exception e) {
                rollbackRedisSeckill(voucherId, userId, normalizedRequestId);
                log.error("同步创建秒杀订单失败，已回滚 Redis 预扣，订单ID: {}", orderId, e);
                throw new RuntimeException("创建秒杀订单失败", e);
            }
        }

        // Redis Lua 已将订单原子写入持久化派发队列，由后台线程异步写 Outbox 并发送 MQ
        return Result.ok(effectiveOrderId);
    }

    private String executeSeckillScript(
            Long voucherId,
            Long userId,
            Long orderId,
            String requestId
    ) {
        int attempts = Math.max(1, redisMaxAttempts);
        long backoff = Math.max(20, redisInitialBackoffMs);
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                String requestKey = RedisConstants.SECKILL_REQUEST_KEY
                        + voucherId + ":" + requestId;
                List<String> stringKeys = Arrays.asList(
                        RedisConstants.SECKILL_STOCK_KEY + voucherId,
                        RedisConstants.SECKILL_USER_KEY + voucherId,
                        RedisConstants.SECKILL_BEGIN_KEY + voucherId,
                        RedisConstants.SECKILL_END_KEY + voucherId,
                        requestKey,
                        RedisConstants.SECKILL_ORDER_QUEUE_KEY
                );
                List<Object> keys = Arrays.asList(stringKeys.toArray(new Object[0]));
                Object[] values = {
                        voucherId.toString(),
                        userId.toString(),
                        String.valueOf(orderId),
                        String.valueOf(System.currentTimeMillis()),
                        asyncEnabled ? "1" : "0",
                        requestId
                };
                if (redissonClient != null) {
                    Object result = redissonClient.getScript(StringCodec.INSTANCE)
                            .eval(
                                    RScript.Mode.READ_WRITE,
                                    SECKILL_SCRIPT_TEXT,
                                    RScript.ReturnType.VALUE,
                                    keys,
                                    values
                            );
                    return result == null ? null : String.valueOf(result);
                }
                return stringRedisTemplate.execute(SECKILL_SCRIPT, stringKeys, values);
            } catch (RedisConnectionFailureException | QueryTimeoutException | RedisException e) {
                if (attempt == attempts) {
                    throw e;
                }
                log.warn("Redis 秒杀命令失败，将在 {}ms 后重试，attempt={}/{}, requestId={}",
                        backoff, attempt, attempts, requestId);
                sleep(backoff);
                backoff = Math.min(backoff * 2, 500);
            }
        }
        return null;
    }

    private String normalizeRequestId(String requestId) {
        if (requestId == null || requestId.trim().isEmpty()) {
            return UUID.randomUUID().toString().replace("-", "");
        }
        String value = requestId.trim();
        return REQUEST_ID_PATTERN.matcher(value).matches() ? value : null;
    }

    private void sleep(long milliseconds) {
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("秒杀重试被中断", e);
        }
    }

    private void rollbackRedisSeckill(Long voucherId, Long userId, String requestId) {
        String requestKey = RedisConstants.SECKILL_REQUEST_KEY
                + voucherId + ":" + requestId;
        stringRedisTemplate.execute(
                SECKILL_ROLLBACK_SCRIPT,
                Arrays.asList(
                        RedisConstants.SECKILL_STOCK_KEY + voucherId,
                        RedisConstants.SECKILL_USER_KEY + voucherId,
                        requestKey
                ),
                voucherId.toString(), userId.toString(), requestId
        );
    }

    private String seckillFailMessage(String result) {
        switch (result) {
            case "-1":
                return "秒杀活动未初始化";
            case "-6":
                return "库存不足";
            case "-3":
                return "不能重复下单";
            case "-4":
                return "秒杀尚未开始";
            case "-5":
                return "秒杀已经结束";
            case "-2":
                return "秒杀订单队列不可用";
            default:
                return "秒杀失败";
        }
    }

    public void createVoucherOrder(VoucherOrder voucherOrder) {
        seckillOrderPersistenceService.createVoucherOrder(voucherOrder);
    }
}
