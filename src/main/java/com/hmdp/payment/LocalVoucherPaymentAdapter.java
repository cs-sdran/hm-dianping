package com.hmdp.payment;

import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.IVoucherPaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 以订单快照生成本地支付结果。HTTP 请求只提供订单号。 */
@Component
@RequiredArgsConstructor
public class LocalVoucherPaymentAdapter {
    private final VoucherOrderMapper orderMapper;
    private final IVoucherPaymentService paymentService;

    public Result pay(long orderId, Long userId) {
        if (userId == null || userId <= 0) {
            return Result.fail("请先登录");
        }
        if (orderId <= 0) {
            return Result.fail("订单号必须大于零");
        }
        VoucherOrder order = orderMapper.selectById(orderId);
        if (order == null || !userId.equals(order.getUserId())) {
            return Result.fail("订单不存在或仍在创建中");
        }
        Long payableAmount = order.getPayableAmountCents();
        if (payableAmount == null || payableAmount <= 0) {
            return Result.fail("订单没有可确认的购券金额快照");
        }
        return paymentService.confirmPayment(orderId, userId, payableAmount);
    }
}
