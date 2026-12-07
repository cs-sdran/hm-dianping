package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

@Data
public class ClaimBatchRequest {

    @JsonProperty("quote_id")
    private String quoteId;

    /** 同一次领取请求重试时沿用这个值。 */
    @JsonProperty("request_id")
    private String requestId;

    /** 从报价明细中选择的券活动 ID。 */
    @JsonProperty("coupon_ids")
    private List<Long> couponIds;
}
