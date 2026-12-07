package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.hmdp.utils.BrowserSafeIdSerializer;
import lombok.Value;

import java.time.OffsetDateTime;
import java.util.List;

/** 对一个候选商家的营业状态和在售商品进行的核验。 */
@Value
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ShopSnapshot {
    long shopId;
    String shopName;
    String publishedHours;
    OffsetDateTime arrivalTime;
    OffsetDateTime checkedAt;
    OpeningStatus openingStatus;
    OpeningSource openingSource;
    MerchantEvidence merchantEvidence;
    List<OfferSnapshot> offers;
    List<CouponSnapshot> coupons;

    public enum OpeningStatus {
        OPEN, CLOSED, TEMPORARILY_CLOSED, UNKNOWN, NOT_FOUND
    }

    public enum OpeningSource {
        MERCHANT_CONFIRMED, PUBLISHED_HOURS, UNKNOWN
    }

    public enum OfferStatus {
        ON_SALE, OFF_SHELF
    }

    public enum CouponKind {
        FREE_CLAIM, SECKILL, LEGACY
    }

    public enum CouponStatus {
        AVAILABLE, LISTED, OFF_SHELF, NOT_STARTED, EXPIRED, SOLD_OUT, UNKNOWN, NO_ACTIVE_OFFER
    }

    @Value
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class MerchantEvidence {
        long recordId;
        String reason;
        OffsetDateTime startsAt;
        OffsetDateTime endsAt;
        OffsetDateTime confirmedAt;
    }

    @Value
    public static class OfferSnapshot {
        @JsonSerialize(using = BrowserSafeIdSerializer.class)
        long offerId;
        String title;
        long priceCents;
        int servesPeople;
        int priceVersion;
        OfferStatus status;
    }

    @Value
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class CouponSnapshot {
        @JsonSerialize(using = BrowserSafeIdSerializer.class)
        Long couponActivityId;
        @JsonSerialize(using = BrowserSafeIdSerializer.class)
        Long voucherId;
        String title;
        CouponKind kind;
        CouponStatus status;
        Long stock;
        OffsetDateTime startsAt;
        OffsetDateTime endsAt;
        @JsonSerialize(contentUsing = BrowserSafeIdSerializer.class)
        List<Long> offerIds;
    }
}
