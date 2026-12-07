package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.hmdp.utils.BrowserSafeIdSerializer;
import lombok.Value;

/** 一条独立套餐报价。某个套餐失效仍可返回其他套餐的报价。 */
@Value
public class QuoteComparisonItem {
    @JsonProperty("offer_id")
    @JsonSerialize(using = BrowserSafeIdSerializer.class)
    Long offerId;
    Integer quantity;
    QuoteResponse quote;
    @JsonProperty("error_message")
    String errorMessage;
}
