package com.hmdp.dto;

import lombok.Value;
import lombok.AllArgsConstructor;

/** 求解器使用的候选优惠券。金额单位为分。 */
@Value
@AllArgsConstructor
public class CouponCandidate {
    Long couponId;
    String discountStage;
    long minSpendCents;
    long discountCents;

    /** 为 null 时没有互斥组。 */
    String exclusiveGroup;

    /** 折扣券的减免比例，1000 个基点表示减免 10%。 */
    Integer discountRateBps;

    /** 本次要另外买券时的价格。已持有券和免费券均为 0。 */
    long purchaseCostCents;

    public CouponCandidate(Long couponId, String discountStage, long minSpendCents,
                           long discountCents, String exclusiveGroup) {
        this(couponId, discountStage, minSpendCents, discountCents, exclusiveGroup, null);
    }

    public CouponCandidate(Long couponId, String discountStage, long minSpendCents,
                           long discountCents, String exclusiveGroup, Integer discountRateBps) {
        this(couponId, discountStage, minSpendCents, discountCents, exclusiveGroup, discountRateBps, 0L);
    }
}
