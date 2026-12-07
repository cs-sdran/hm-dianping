package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.hmdp.utils.BrowserSafeIdSerializer;
import lombok.Data;

import java.util.List;

@Data
public class ClaimBatchResponse {

    @JsonProperty("batch_id")
    @JsonSerialize(using = BrowserSafeIdSerializer.class)
    private Long batchId;

    private String status;
    private List<ClaimItemResult> items;
}
