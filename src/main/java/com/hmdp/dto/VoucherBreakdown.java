package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.hmdp.utils.BrowserSafeIdSerializer;
import lombok.Data;

@Data
public class VoucherBreakdown {

    @JsonProperty("coupon_id")
    @JsonSerialize(using = BrowserSafeIdSerializer.class)
    private Long couponId;

    @JsonProperty("discount_cents")
    private Long discountCents;

    @JsonProperty("requires_claim")
    private Boolean requiresClaim;

    @JsonProperty("requires_purchase")
    private boolean requiresPurchase;

    @JsonProperty("purchase_cost_cents")
    private long purchaseCostCents;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonProperty("seckill_voucher_id")
    @JsonSerialize(using = BrowserSafeIdSerializer.class)
    private Long seckillVoucherId;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonProperty("pending_order_id")
    private String pendingOrderId;

    @JsonProperty("rule_version")
    private Integer ruleVersion;
}
