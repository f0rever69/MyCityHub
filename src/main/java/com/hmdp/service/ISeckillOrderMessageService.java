package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.entity.SeckillOrderMessage;
import com.hmdp.entity.VoucherOrder;

public interface ISeckillOrderMessageService extends IService<SeckillOrderMessage> {

    void recordPending(VoucherOrder order, String messageBody);

    void recordSendFailure(VoucherOrder order, String messageBody, Exception e);

    void markSent(Long orderId);

    void markConsumed(Long orderId);

    void markRetryFailure(SeckillOrderMessage message, Exception e);
}
