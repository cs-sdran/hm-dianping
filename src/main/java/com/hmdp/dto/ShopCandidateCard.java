package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.hmdp.entity.Shop;
import lombok.Value;

/** 智能找店卡片，保留原商家字段，同时给出预算判断依据。 */
@Value
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ShopCandidateCard {

    @JsonUnwrapped
    Shop shop;
    Long registeredAvgPriceCents;
    Long lowestOfferPriceCents;
    OfferEstimate offerEstimate;
    BudgetSource budgetSource;
    Boolean withinBudget;

    public enum BudgetSource {
        REGISTERED_AVG_PRICE, GROUP_OFFER
    }

    @Value
    public static class OfferEstimate {
        Long offerId;
        String offerTitle;
        long unitPriceCents;
        int servesPeople;
        int quantity;
        long totalPriceCents;
        long perPersonCents;
    }
}
