package com.hmdp.service;

import com.hmdp.dto.Result;



import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.entity.CouponActivity;



public interface ICouponActivityService extends IService<CouponActivity>{
  
  public Result selectByOfferId(long offerId);
}
