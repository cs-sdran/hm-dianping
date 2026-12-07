package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.entity.UserCoupon;

import java.util.List;

public interface IUserCouponService extends IService<UserCoupon> {

    /** 查询指定用户的券包，保留已使用记录及来源。 */
    List<UserCoupon> listByUserId(Long userId);
}
