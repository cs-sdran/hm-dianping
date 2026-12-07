package com.hmdp.dto;

import lombok.Data;

/** 服务端核验过的购券选项，可能已有一笔待支付的秒杀订单。 */
@Data
public class PaidVoucherQuoteOption {
    private Long activityId;
    private Long purchaseCostCents;
    private Long pendingOrderId;
}
