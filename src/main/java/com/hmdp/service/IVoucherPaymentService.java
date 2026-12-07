package com.hmdp.service;

import com.hmdp.dto.Result;

public interface IVoucherPaymentService {
    /** 金额由服务端支付适配器提供。 */
    Result confirmPayment(long orderId, Long userId, long paidAmountCents);
}
