package com.hmdp.mapper;

import java.time.LocalDateTime;
import java.util.List;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import com.hmdp.dto.PaidVoucherQuoteOption;
import com.hmdp.dto.ShopCouponActivity;
import com.hmdp.entity.CouponActivity;

import org.apache.ibatis.annotations.Param;

public interface CouponActivityMapper extends BaseMapper<CouponActivity>
{
   List<CouponActivity> selectByOfferId(@Param ("offerId")long OfferId);

   int decreaseStockIfAvailable(@Param("id") long id, @Param("now") LocalDateTime now);

   List<PaidVoucherQuoteOption> selectPaidQuoteOptions(@Param("offerId") long offerId,
                                                      @Param("userId") long userId,
                                                      @Param("now") LocalDateTime now);

   List<ShopCouponActivity> selectForShopVerification(@Param("shopIds") List<Long> shopIds);
}
