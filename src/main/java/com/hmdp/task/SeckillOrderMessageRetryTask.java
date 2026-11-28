package com.hmdp.task;

import com.hmdp.entity.SeckillOrderMessage;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.impl.SeckillOrderMessageServiceImpl;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.hmdp.config.RocketMqConstants.SECKILL_ORDER_TAG;
import static com.hmdp.config.RocketMqConstants.SECKILL_ORDER_TOPIC;

@Slf4j
@Component
@ConditionalOnProperty(name = "rocketmq.enabled", havingValue = "true", matchIfMissing = true)
public class SeckillOrderMessageRetryTask {

    @Resource
    private SeckillOrderMessageServiceImpl seckillOrderMessageService;

    @Resource
    private RocketMQTemplate rocketMQTemplate;

    @Resource
    private IVoucherOrderService voucherOrderService;

    @Autowired(required = false)
    private RedissonClient redissonClient;

    @Scheduled(fixedDelay = 10000)
    public void retrySendFailedMessages() {
        runWithLock("lock:task:seckill-order-retry-send", this::doRetrySendFailedMessages);
    }

    private void doRetrySendFailedMessages() {
        List<SeckillOrderMessage> messages = seckillOrderMessageService.lambdaQuery()
                .eq(SeckillOrderMessage::getStatus, SeckillOrderMessageServiceImpl.STATUS_SEND_FAILED)
                .le(SeckillOrderMessage::getNextRetryTime, LocalDateTime.now())
                .orderByAsc(SeckillOrderMessage::getNextRetryTime)
                .last("limit 20")
                .list();
        for (SeckillOrderMessage message : messages) {
            try {
                rocketMQTemplate.convertAndSend(
                        SECKILL_ORDER_TOPIC + ":" + SECKILL_ORDER_TAG,
                        message.getMessageBody()
                );
                seckillOrderMessageService.markSent(message.getOrderId());
                log.info("秒杀订单消息补偿发送成功，orderId={}", message.getOrderId());
            } catch (Exception e) {
                seckillOrderMessageService.markRetryFailure(message, e);
            }
        }
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 30000)
    public void resendUnconsumedMessages() {
        runWithLock("lock:task:seckill-order-resend-unconsumed", this::doResendUnconsumedMessages);
    }

    private void doResendUnconsumedMessages() {
        LocalDateTime deadline = LocalDateTime.now().minusMinutes(1);
        List<SeckillOrderMessage> messages = seckillOrderMessageService.lambdaQuery()
                .eq(SeckillOrderMessage::getStatus, SeckillOrderMessageServiceImpl.STATUS_SENT)
                .le(SeckillOrderMessage::getUpdateTime, deadline)
                .orderByAsc(SeckillOrderMessage::getUpdateTime)
                .last("limit 20")
                .list();
        for (SeckillOrderMessage message : messages) {
            if (voucherOrderService.getById(message.getOrderId()) != null) {
                seckillOrderMessageService.markConsumed(message.getOrderId());
                continue;
            }
            try {
                rocketMQTemplate.convertAndSend(
                        SECKILL_ORDER_TOPIC + ":" + SECKILL_ORDER_TAG,
                        message.getMessageBody()
                );
                log.warn("重新发送未消费的秒杀订单消息，orderId={}", message.getOrderId());
            } catch (Exception e) {
                seckillOrderMessageService.markRetryFailure(message, e);
            }
        }
    }

    private void runWithLock(String lockKey, Runnable task) {
        if (redissonClient == null) {
            task.run();
            return;
        }
        RLock lock = redissonClient.getLock(lockKey);
        boolean locked = false;
        try {
            locked = lock.tryLock(0, TimeUnit.SECONDS);
            if (!locked) {
                log.debug("其他实例正在执行秒杀补偿任务，lockKey={}", lockKey);
                return;
            }
            task.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("等待秒杀补偿任务锁被中断，lockKey={}", lockKey);
        } finally {
            if (locked && lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}
