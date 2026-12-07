package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 生成时的报价快照，保留当时的价格和抵扣明细。 */
@Data
@TableName("tb_checkout_quote")
public class CheckoutQuote {

    @TableId(value = "quote_id", type = IdType.INPUT)
    private String quoteId;

    private Long userId;
    private Long offerId;
    private Integer quantity;
    private Long unitPriceCents;
    private Integer priceVersion;
    private Long originalAmountCents;
    private Long orderPayableCents;
    private Long totalCashOutlayCents;
    private String optimality;
    private String couponBreakdown;
    private LocalDateTime createdAt;
    private LocalDateTime expiresAt;
}
