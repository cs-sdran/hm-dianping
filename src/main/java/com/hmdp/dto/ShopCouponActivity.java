package com.hmdp.dto;

import com.hmdp.entity.CouponActivity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 一条套餐与券活动的关联，用于按商家批量核验。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ShopCouponActivity extends CouponActivity {
    private Long shopId;
    private Long offerId;
}
