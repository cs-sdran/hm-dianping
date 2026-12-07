package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.hmdp.utils.BrowserSafeIdSerializer;
import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

@Data
public class QuoteResponse {

    @JsonProperty("quote_id")
    private String quoteId;

    @JsonProperty("offer_id")
    @JsonSerialize(using = BrowserSafeIdSerializer.class)
    private Long offerId;

    private Integer quantity;

    @JsonProperty("expires_at")
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private OffsetDateTime expiresAt;

    @JsonProperty("original_amount_cents")
    private Long originalAmountCents;

    @JsonProperty("order_payable_cents")
    private Long orderPayableCents;

    @JsonProperty("purchase_cost_cents")
    private Long purchaseCostCents;

    @JsonProperty("total_cash_outlay_cents")
    private Long totalCashOutlayCents;

    private String optimality;

    @JsonProperty("coupon_breakdown")
    private List<VoucherBreakdown> couponBreakdown;
}
