package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillOrderMessageService;
import com.hmdp.service.ISeckillVoucherService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;

@Slf4j
@Service
public class SeckillOrderPersistenceService {

    @Resource
    private VoucherOrderMapper voucherOrderMapper;

    @Resource
    private ISeckillVoucherService seckillVoucherService;

    @Resource
    private ISeckillOrderMessageService seckillOrderMessageService;

    @Transactional
    public void createVoucherOrder(VoucherOrder order) {
        persistOrder(order, true);
    }

    @Transactional
    public void createVoucherOrderSynchronously(VoucherOrder order) {
        persistOrder(order, false);
    }

    private void persistOrder(VoucherOrder order, boolean markMessageConsumed) {
        Long userId = order.getUserId();
        Long voucherId = order.getVoucherId();
        Long count = voucherOrderMapper.selectCount(new QueryWrapper<VoucherOrder>()
                .eq("user_id", userId)
                .eq("voucher_id", voucherId));
        if (count != null && count > 0) {
            log.warn("忽略重复秒杀订单，userId={}, voucherId={}, orderId={}",
                    userId, voucherId, order.getId());
            markConsumedIfNeeded(order, markMessageConsumed);
            return;
        }

        try {
            voucherOrderMapper.insert(order);
        } catch (DuplicateKeyException e) {
            log.warn("忽略重复秒杀订单落库，orderId={}, userId={}, voucherId={}",
                    order.getId(), userId, voucherId);
            markConsumedIfNeeded(order, markMessageConsumed);
            return;
        }

        boolean success = seckillVoucherService.update()
                .setSql("stock=stock-1")
                .eq("voucher_id", voucherId)
                .gt("stock", 0)
                .update();
        if (!success) {
            log.error("MySQL 秒杀库存不足，voucherId={}, orderId={}", voucherId, order.getId());
            throw new IllegalStateException("MySQL 秒杀库存不足");
        }
        markConsumedIfNeeded(order, markMessageConsumed);
    }

    private void markConsumedIfNeeded(VoucherOrder order, boolean markMessageConsumed) {
        if (markMessageConsumed) {
            seckillOrderMessageService.markConsumed(order.getId());
        }
    }
}
