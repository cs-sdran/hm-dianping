package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.hmdp.utils.BrowserSafeIdSerializer;
import lombok.Data;

@Data
public class ClaimItemResult {

    @JsonProperty("claim_item_id")
    @JsonSerialize(using = BrowserSafeIdSerializer.class)
    private Long claimItemId;

    @JsonProperty("coupon_id")
    @JsonSerialize(using = BrowserSafeIdSerializer.class)
    private Long couponId;

    private String status;

    @JsonProperty("user_coupon_id")
    @JsonSerialize(using = BrowserSafeIdSerializer.class)
    private Long userCouponId;

    @JsonProperty("failure_code")
    private String failureCode;
}
