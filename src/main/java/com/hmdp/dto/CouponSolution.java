package com.hmdp.dto;

import lombok.Value;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 求解器选中的优惠组合。金额单位为分。 */
@Value
public class CouponSolution {
    long orderPayableCents;
    long purchaseCostCents;
    List<AppliedCoupon> appliedCoupons;
    Optimality optimality;

    public CouponSolution(long orderPayableCents, List<AppliedCoupon> appliedCoupons) {
        this(orderPayableCents, appliedCoupons, Optimality.EXACT);
    }

    public CouponSolution(long orderPayableCents, List<AppliedCoupon> appliedCoupons, Optimality optimality) {
        this(orderPayableCents, appliedCoupons, optimality, 0L);
    }

    public CouponSolution(long orderPayableCents, List<AppliedCoupon> appliedCoupons, Optimality optimality,
                          long purchaseCostCents) {
        this.orderPayableCents = orderPayableCents;
        this.purchaseCostCents = purchaseCostCents;
        this.appliedCoupons = Collections.unmodifiableList(new ArrayList<>(appliedCoupons));
        this.optimality = optimality;
    }

    public long getTotalCashOutlayCents() {
        return Math.addExact(orderPayableCents, purchaseCostCents);
    }

    public enum Optimality {
        EXACT("exact"),
        HEURISTIC("heuristic");

        private final String value;

        Optimality(String value) {
            this.value = value;
        }

        public String getValue() {
            return value;
        }
    }

    @Value
    public static class AppliedCoupon {
        Long couponId;
        long discountCents;
    }
}
