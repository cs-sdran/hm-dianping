package com.hmdp.event;

import lombok.Value;

/** 事务提交后提示处理器读取数据库中的支付事件。 */
@Value
public class VoucherPaymentConfirmedEvent {
    long orderId;
}
