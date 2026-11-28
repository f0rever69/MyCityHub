package com.hmdp.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.entity.SeckillOrderMessage;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.SeckillOrderMessageMapper;
import com.hmdp.service.ISeckillOrderMessageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Slf4j
@Service
public class SeckillOrderMessageServiceImpl
        extends ServiceImpl<SeckillOrderMessageMapper, SeckillOrderMessage>
        implements ISeckillOrderMessageService {

    public static final int STATUS_SEND_FAILED = 1;
    public static final int STATUS_SENT = 2;
    public static final int STATUS_CONSUMED = 3;
    public static final int STATUS_DEAD = 4;

    private static final int MAX_RETRY_COUNT = 5;

    @Override
    public void recordPending(VoucherOrder order, String messageBody) {
        SeckillOrderMessage message = new SeckillOrderMessage()
                .setId(order.getId())
                .setOrderId(order.getId())
                .setVoucherId(order.getVoucherId())
                .setUserId(order.getUserId())
                .setMessageBody(messageBody)
                .setStatus(STATUS_SEND_FAILED)
                .setRetryCount(0)
                .setNextRetryTime(LocalDateTime.now().plusSeconds(10));
        saveOrUpdate(message);
    }

    @Override
    public void recordSendFailure(VoucherOrder order, String messageBody, Exception e) {
        SeckillOrderMessage message = new SeckillOrderMessage()
                .setId(order.getId())
                .setOrderId(order.getId())
                .setVoucherId(order.getVoucherId())
                .setUserId(order.getUserId())
                .setMessageBody(messageBody)
                .setStatus(STATUS_SEND_FAILED)
                .setRetryCount(0)
                .setLastError(limitError(e))
                .setNextRetryTime(LocalDateTime.now().plusSeconds(10));
        saveOrUpdate(message);
    }

    @Override
    public void markSent(Long orderId) {
        lambdaUpdate()
                .eq(SeckillOrderMessage::getOrderId, orderId)
                .ne(SeckillOrderMessage::getStatus, STATUS_CONSUMED)
                .set(SeckillOrderMessage::getStatus, STATUS_SENT)
                .set(SeckillOrderMessage::getLastError, null)
                .set(SeckillOrderMessage::getNextRetryTime, null)
                .update();
    }

    @Override
    public void markConsumed(Long orderId) {
        lambdaUpdate()
                .eq(SeckillOrderMessage::getOrderId, orderId)
                .set(SeckillOrderMessage::getStatus, STATUS_CONSUMED)
                .set(SeckillOrderMessage::getLastError, null)
                .set(SeckillOrderMessage::getNextRetryTime, null)
                .update();
    }

    @Override
    public void markRetryFailure(SeckillOrderMessage message, Exception e) {
        int retryCount = message.getRetryCount() == null ? 0 : message.getRetryCount() + 1;
        boolean dead = retryCount >= MAX_RETRY_COUNT;
        lambdaUpdate()
                .eq(SeckillOrderMessage::getId, message.getId())
                .set(SeckillOrderMessage::getStatus, dead ? STATUS_DEAD : STATUS_SEND_FAILED)
                .set(SeckillOrderMessage::getRetryCount, retryCount)
                .set(SeckillOrderMessage::getLastError, limitError(e))
                .set(SeckillOrderMessage::getNextRetryTime, dead ? null : LocalDateTime.now().plusSeconds(30L * retryCount))
                .update();
        if (dead) {
            log.error("秒杀订单消息重试超过上限，orderId={}", message.getOrderId(), e);
        }
    }

    private String limitError(Exception e) {
        String message = e.getMessage();
        if (StrUtil.isBlank(message)) {
            message = e.getClass().getName();
        }
        return StrUtil.subPre(message, 500);
    }
}
