package com.hmdp.dto;

import lombok.Data;

import java.time.OffsetDateTime;

@Data
public class ShopSearchRequest {

    private Integer typeId;
    private Double x;
    private Double y;
    private Integer radiusMeters;
    private OffsetDateTime arrivalTime;
    private Integer people;
    private Long budgetPerPersonCents;
    private String foodKeyword;
    private Integer current = 1;
}
