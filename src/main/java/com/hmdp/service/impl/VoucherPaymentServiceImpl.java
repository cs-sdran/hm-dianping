package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.hmdp.dto.Result;
import com.hmdp.dto.VoucherPaymentReceipt;
import com.hmdp.entity.CouponActivity;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.entity.VoucherPaymentEvent;
import com.hmdp.event.VoucherPaymentConfirmedEvent;
import com.hmdp.mapper.CouponActivityMapper;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.mapper.VoucherPaymentEventMapper;
import com.hmdp.service.IVoucherPaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class VoucherPaymentServiceImpl implements IVoucherPaymentService {
    private static final int UNPAID = 1;
    private static final int PAID = 2;

    private final VoucherOrderMapper orderMapper;
    private final VoucherPaymentEventMapper paymentMapper;
    private final CouponActivityMapper activityMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock businessClock;

    @Override
    @Transactional
    public Result confirmPayment(long orderId, Long userId, long paidAmountCents) {
        if (userId == null || userId <= 0) {
            return Result.fail("请先登录");
        }

        // 先锁对应订单，并发确认的后一个请求会读到前一个的结果。
        VoucherOrder order = orderMapper.selectOne(new QueryWrapper<VoucherOrder>()
                .eq("id", orderId).eq("user_id", userId).last("FOR UPDATE"));
        if (order == null) {
            return Result.fail("订单不存在或仍在创建中");
        }
        Long expectedAmount = order.getPayableAmountCents();
        if (expectedAmount == null || expectedAmount <= 0) {
            return Result.fail("订单没有可确认的购券金额快照");
        }
        if (paidAmountCents != expectedAmount) {
            return Result.fail("实付金额与订单应付金额不符");
        }

        if (!Integer.valueOf(UNPAID).equals(order.getStatus())) {
            VoucherPaymentEvent existing = paymentMapper.selectOne(new QueryWrapper<VoucherPaymentEvent>()
                    .eq("order_id", orderId).last("FOR UPDATE"));
            return existing == null ? Result.fail("当前订单状态无法确认支付") : receipt(existing);
        }
        CouponActivity activity = activityMapper.selectOne(new QueryWrapper<CouponActivity>()
                .eq("seckill_voucher_id", order.getVoucherId()));
        if (activity == null) {
            return Result.fail("此秒杀券尚未配置付费券活动");
        }

        LocalDateTime paidAt = LocalDateTime.now(businessClock).withNano(0);
        int updated = orderMapper.update(null, new UpdateWrapper<VoucherOrder>()
                .eq("id", orderId).eq("status", UNPAID).set("status", PAID).set("pay_time", paidAt));
        if (updated != 1) {
            throw new IllegalStateException("订单支付状态更新失败");
        }

        VoucherPaymentEvent payment = new VoucherPaymentEvent();
        payment.setOrderId(orderId);
        payment.setUserId(userId);
        payment.setCouponActivityId(activity.getId());
        payment.setPaymentReference(UUID.randomUUID().toString());
        payment.setAmountCents(paidAmountCents);
        payment.setPaidAt(paidAt);
        if (paymentMapper.insert(payment) != 1) {
            throw new IllegalStateException("支付成功事件保存失败");
        }
        return receipt(payment);
    }

    private Result receipt(VoucherPaymentEvent payment) {
        if (payment.getFulfilledAt() == null) {
            eventPublisher.publishEvent(new VoucherPaymentConfirmedEvent(payment.getOrderId()));
        }
        return Result.ok(new VoucherPaymentReceipt(payment.getOrderId().toString(), payment.getPaymentReference(),
                payment.getAmountCents(), payment.getPaidAt()));
    }
}
