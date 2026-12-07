package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 用户一次提交的批量领券请求。 */
@Data
@TableName("tb_coupon_claim_batch")
public class CouponClaimBatch {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String quoteId;
    private String requestId;
    private String requestHash;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
