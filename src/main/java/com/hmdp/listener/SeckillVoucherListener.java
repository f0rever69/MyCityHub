package com.hmdp.listener;

import cn.hutool.json.JSONUtil;
import com.hmdp.config.RocketMqConstants;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.impl.VoucherOrderServiceImpl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import javax.annotation.Resource;

@Component
@ConditionalOnProperty(name = "rocketmq.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
@RocketMQMessageListener(
        topic = RocketMqConstants.SECKILL_ORDER_TOPIC,
        selectorExpression = RocketMqConstants.SECKILL_ORDER_TAG,
        consumerGroup = RocketMqConstants.SECKILL_ORDER_CONSUMER_GROUP
)
public class SeckillVoucherListener implements RocketMQListener<String> {

    @Resource
    private VoucherOrderServiceImpl voucherOrderService;

    @Override
    public void onMessage(String msg) {
        VoucherOrder voucherOrder = JSONUtil.toBean(msg, VoucherOrder.class);
        log.info("收到 RocketMQ 秒杀订单消息: {}", voucherOrder);
        try {
            voucherOrderService.createVoucherOrder(voucherOrder);
        } catch (Exception e) {
            log.error("处理 RocketMQ 秒杀订单消息失败，msg={}", msg, e);
            throw e;
        }
    }
}
