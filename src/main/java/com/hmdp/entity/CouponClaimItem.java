package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 一个领券批次中单张券的领取明细。 */
@Data
@TableName("tb_coupon_claim_item")
public class CouponClaimItem {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long batchId;
    private Long couponActivityId;
    private String status;

    // 领取成功后关联券包记录，失败时记录原因码。
    private Long userCouponId;
    private String failureCode;

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
