package com.hmdp.dto;

import lombok.Data;

@Data
public class ReviewReference {
    private Long shopId;
    private ReviewEvidence.SourceType sourceType;
    private Long sourceId;
}
