package com.hmdp.service.impl;

import cn.hutool.json.JSONUtil;
import com.hmdp.config.RocketMqConstants;
import com.hmdp.entity.SeckillOrderMessage;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.ISeckillOrderMessageService;
import com.hmdp.utils.RedisConstants;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 从持久化 Redis 队列中异步生成 Outbox 记录并发送 RocketMQ。
 */
@Slf4j
@Component
@ConditionalOnProperty(
        name = {"rocketmq.enabled", "seckill.async-enabled"},
        havingValue = "true",
        matchIfMissing = true
)
public class SeckillOrderDispatchService {

    private static final DefaultRedisScript<Long> REQUEUE_SCRIPT = new DefaultRedisScript<>(
            "local removed=redis.call('lrem',KEYS[1],1,ARGV[1]);" +
                    "if removed>0 then redis.call('lpush',KEYS[2],ARGV[1]);end;" +
                    "return removed;",
            Long.class
    );

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private ISeckillOrderMessageService seckillOrderMessageService;

    @Resource
    private RocketMQTemplate rocketMQTemplate;

    @Value("${seckill.dispatch.workers:8}")
    private int workerCount = 8;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final List<Thread> workers = new ArrayList<>();

    @PostConstruct
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        int actualWorkers = Math.max(1, workerCount);
        for (int index = 0; index < actualWorkers; index++) {
            final int workerIndex = index;
            Thread worker = new Thread(() -> runWorker(workerIndex), "seckill-order-dispatcher-" + index);
            worker.start();
            workers.add(worker);
        }
        log.info("秒杀订单异步派发器已启动，workerCount={}", actualWorkers);
    }

    @PreDestroy
    public void stop() {
        running.set(false);
        for (Thread worker : workers) {
            worker.interrupt();
        }
        for (Thread worker : workers) {
            try {
                worker.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void runWorker(int workerIndex) {
        String processingKey = RedisConstants.SECKILL_ORDER_PROCESSING_KEY + workerIndex;
        recoverProcessing(processingKey);
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            String payload = null;
            try {
                payload = stringRedisTemplate.opsForList().rightPopAndLeftPush(
                        RedisConstants.SECKILL_ORDER_QUEUE_KEY,
                        processingKey,
                        2,
                        TimeUnit.SECONDS
                );
                if (payload == null) {
                    continue;
                }
                processPayload(payload);
                stringRedisTemplate.opsForList().remove(processingKey, 1, payload);
            } catch (Exception e) {
                if (!running.get()) {
                    break;
                }
                log.error("异步处理秒杀订单失败，worker={}, payload={}", workerIndex, payload, e);
                if (payload != null) {
                    requeue(processingKey, payload);
                    sleepBeforeRetry();
                }
            }
        }
    }

    void processPayload(String payload) {
        VoucherOrder order = parsePayload(payload);
        SeckillOrderMessage existing = seckillOrderMessageService.getById(order.getId());
        if (existing != null
                && Integer.valueOf(SeckillOrderMessageServiceImpl.STATUS_CONSUMED).equals(existing.getStatus())) {
            return;
        }

        String messageBody = JSONUtil.toJsonStr(order);
        if (existing == null) {
            seckillOrderMessageService.recordPending(order, messageBody);
        }
        try {
            rocketMQTemplate.convertAndSend(
                    RocketMqConstants.SECKILL_ORDER_TOPIC + ":" + RocketMqConstants.SECKILL_ORDER_TAG,
                    messageBody
            );
            seckillOrderMessageService.markSent(order.getId());
        } catch (Exception e) {
            log.error("异步发送 RocketMQ 消息失败，orderId={}", order.getId(), e);
            seckillOrderMessageService.recordSendFailure(order, messageBody, e);
        }
    }

    private VoucherOrder parsePayload(String payload) {
        String[] values = payload.split(":", 3);
        if (values.length != 3) {
            throw new IllegalArgumentException("非法秒杀订单队列消息: " + payload);
        }
        return new VoucherOrder()
                .setId(Long.valueOf(values[0]))
                .setUserId(Long.valueOf(values[1]))
                .setVoucherId(Long.valueOf(values[2]));
    }

    private void recoverProcessing(String processingKey) {
        try {
            String payload;
            while ((payload = stringRedisTemplate.opsForList()
                    .rightPopAndLeftPush(processingKey, RedisConstants.SECKILL_ORDER_QUEUE_KEY)) != null) {
                log.warn("恢复未完成的秒杀订单派发任务，processingKey={}, payload={}", processingKey, payload);
            }
        } catch (Exception e) {
            log.error("恢复秒杀订单派发任务失败，processingKey={}", processingKey, e);
        }
    }

    private void requeue(String processingKey, String payload) {
        try {
            stringRedisTemplate.execute(
                    REQUEUE_SCRIPT,
                    Arrays.asList(processingKey, RedisConstants.SECKILL_ORDER_QUEUE_KEY),
                    payload
            );
        } catch (Exception e) {
            log.error("秒杀订单派发任务重新入队失败，processingKey={}, payload={}", processingKey, payload, e);
        }
    }

    private void sleepBeforeRetry() {
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
