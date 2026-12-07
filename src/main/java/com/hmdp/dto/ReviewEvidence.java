package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ReviewEvidence {
    private SourceType sourceType;
    private Long sourceId;
    private Long blogId;
    private Long shopId;
    private String title;
    private String text;

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private LocalDateTime createdAt;

    private Boolean verifiedRedeemed;
    private String revision;

    public enum SourceType {
        BLOG, COMMENT
    }
}
