package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.hmdp.utils.BrowserSafeIdSerializer;
import lombok.Value;

import java.util.List;

@Value
public class QuoteDiff {
    @JsonProperty("batch_id")
    @JsonSerialize(using = BrowserSafeIdSerializer.class)
    Long batchId;

    @JsonProperty("previous_quote")
    QuoteResponse previousQuote;

    @JsonProperty("new_quote")
    QuoteResponse newQuote;

    @JsonProperty("payable_delta_cents")
    long payableDeltaCents;

    List<Change> changes;

    @JsonProperty("total_cash_outlay_delta_cents")
    public long getTotalCashOutlayDeltaCents() {
        return newQuote.getTotalCashOutlayCents() - previousQuote.getTotalCashOutlayCents();
    }

    @Value
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Change {
        String code;

        @JsonProperty("coupon_id")
        @JsonSerialize(using = BrowserSafeIdSerializer.class)
        Long couponId;

        @JsonProperty("previous_discount_cents")
        Long previousDiscountCents;

        @JsonProperty("new_discount_cents")
        Long newDiscountCents;
    }
}
