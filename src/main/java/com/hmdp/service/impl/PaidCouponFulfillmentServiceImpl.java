package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.hmdp.entity.UserCoupon;
import com.hmdp.entity.VoucherPaymentEvent;
import com.hmdp.mapper.VoucherPaymentEventMapper;
import com.hmdp.service.IPaidCouponFulfillmentService;
import com.hmdp.service.IUserCouponService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class PaidCouponFulfillmentServiceImpl implements IPaidCouponFulfillmentService {
    private final VoucherPaymentEventMapper paymentMapper;
    private final IUserCouponService userCouponService;
    private final Clock businessClock;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fulfill(long orderId) {
        VoucherPaymentEvent payment = paymentMapper.selectOne(new QueryWrapper<VoucherPaymentEvent>()
                .eq("order_id", orderId).last("FOR UPDATE"));
        if (payment == null || payment.getFulfilledAt() != null) {
            return;
        }

        LocalDateTime now = LocalDateTime.now(businessClock).withNano(0);
        // 原秒杀订单已经扣过库存。这里依据已提交的支付事件发券，并保留订单来源。
        UserCoupon coupon = new UserCoupon();
        coupon.setUserId(payment.getUserId());
        coupon.setCouponActivityId(payment.getCouponActivityId());
        coupon.setStatus("AVAILABLE");
        coupon.setSourceType("seckill_order");
        coupon.setSourceId(orderId);
        coupon.setCreatedAt(now);
        if (!userCouponService.save(coupon)) {
            throw new IllegalStateException("付费券入包失败");
        }

        int updated = paymentMapper.update(null, new UpdateWrapper<VoucherPaymentEvent>()
                .eq("order_id", orderId).isNull("fulfilled_at")
                .set("user_coupon_id", coupon.getId()).set("fulfilled_at", now));
        if (updated != 1) {
            throw new IllegalStateException("付费券到账结果保存失败");
        }
    }
}
