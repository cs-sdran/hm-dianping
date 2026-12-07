package com.hmdp.dto;

import lombok.Data;

import java.time.OffsetDateTime;
import java.util.List;

@Data
public class ShopVerifyRequest {
    private List<Long> shopIds;
    private OffsetDateTime arrivalTime;
}
