package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 支付成功后持久化，直到对应券写入用户券包。 */
@Data
@TableName("tb_voucher_payment_event")
public class VoucherPaymentEvent {
    @TableId(value = "order_id", type = IdType.INPUT)
    private Long orderId;
    private Long userId;
    private Long couponActivityId;
    private String paymentReference;
    private Long amountCents;
    private LocalDateTime paidAt;
    private Long userCouponId;
    private LocalDateTime fulfilledAt;
}
