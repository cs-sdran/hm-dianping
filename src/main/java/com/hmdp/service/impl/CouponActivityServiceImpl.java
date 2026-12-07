package com.hmdp.service.impl;

import java.util.List;


import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.entity.CouponActivity;
import com.hmdp.mapper.CouponActivityMapper;
import com.hmdp.service.ICouponActivityService;

@Service 
public class CouponActivityServiceImpl extends  ServiceImpl<CouponActivityMapper,CouponActivity> implements ICouponActivityService {


 @Override
public Result selectByOfferId(long offerId) {
    List<CouponActivity> activities = baseMapper.selectByOfferId(offerId);
    return Result.ok(activities);
}
  
}
