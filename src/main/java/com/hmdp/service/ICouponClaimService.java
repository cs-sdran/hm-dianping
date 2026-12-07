package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.dto.Result;
import com.hmdp.entity.UserCoupon;

public interface ICouponClaimService extends IService<UserCoupon> {

    Result claimOne(long userId, long couponActivityId, long claimItemId);
}
