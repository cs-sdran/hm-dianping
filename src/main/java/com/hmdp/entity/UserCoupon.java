package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 用户券包里的一张已到账优惠券。 */
@Data
@TableName("tb_user_coupon")
public class UserCoupon {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long userId;
    private Long couponActivityId;
    private String status;

    // 来源类型决定 sourceId 是领取明细 ID 还是秒杀订单 ID。
    private String sourceType;
    private Long sourceId;

    private LocalDateTime createdAt;
}
