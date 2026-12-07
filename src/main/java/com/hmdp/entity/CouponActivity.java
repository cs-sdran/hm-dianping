package com.hmdp.entity;

import java.time.LocalDateTime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;

@Data 
@TableName ("tb_coupon_activity")
public class CouponActivity {
  /**
     * 主键 ID
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 付费券关联原秒杀券，免费领取活动为空。 */
    private Long seckillVoucherId;

    /**
     * 活动标题 (例: 【演示】商家满200减10)
     */
    private String title;

    /**
     * 优惠阶段/类型 (例: MERCHANT_FIXED, PLATFORM_FIXED)
     */
    private String discountStage;

    /** 同一互斥组的券在一笔订单里最多使用一张。 */
    private String exclusiveGroup;

    /**
     * 最低消费金额 (单位: 分)
     */
    private Long minSpendCents;

    /**
     * 优惠减免金额 (单位: 分)
     */
    private Long discountCents;

    /** 折扣券的减免比例，1000 个基点表示减免 10%。 */
    private Integer discountRateBps;

    /**
     * 库存数量
     */
    private Integer stock;

    /**
     * 活动开始时间
     */
    private LocalDateTime startsAt;

    /**
     * 活动结束时间
     */
    private LocalDateTime endsAt;

    /**
     * 状态 (1: 启用, 0: 禁用 等，对应 tinyint)
     */
    private Integer status;

    /**
     * 规则版本号
     */
    private Integer ruleVersion;
}
