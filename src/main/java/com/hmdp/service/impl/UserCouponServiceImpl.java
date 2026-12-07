package com.hmdp.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.entity.UserCoupon;
import com.hmdp.mapper.UserCouponMapper;
import com.hmdp.service.IUserCouponService;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class UserCouponServiceImpl extends ServiceImpl<UserCouponMapper, UserCoupon>
        implements IUserCouponService {

    @Override
    public List<UserCoupon> listByUserId(Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("用户ID必须大于零");
        }
        return query()
                .eq("user_id", userId)
                .list();
    }
}
