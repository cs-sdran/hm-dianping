package com.hmdp;

import cn.hutool.json.JSONUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.dto.ClaimBatchRequest;
import com.hmdp.dto.ClaimBatchResponse;
import com.hmdp.dto.QuoteRequest;
import com.hmdp.dto.ShopSnapshot;
import com.hmdp.dto.VoucherBreakdown;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CheckoutIdSerializationTest {
    private static final long LARGE_ID = 2128383256070930433L;
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void offerIdSurvivesTheTripFromShopVerificationToQuoteRequest() throws Exception {
        ShopSnapshot.OfferSnapshot offer = new ShopSnapshot.OfferSnapshot(
                LARGE_ID, "双人套餐", 14800L, 2, 1, ShopSnapshot.OfferStatus.ON_SALE);
        JsonNode json = mapper.valueToTree(offer);
        assertTrue(json.get("offerId").isTextual());
        assertTrue(json.get("priceCents").isIntegralNumber());

        QuoteRequest quoteRequest = mapper.readValue(
                "{\"offer_id\":" + json.get("offerId") + ",\"quantity\":1}", QuoteRequest.class);
        assertEquals(LARGE_ID, quoteRequest.getOfferId().longValue());
    }

    @Test
    void couponAndBatchKeepExactIdsAndSavedQuoteStillSupportsClaiming() throws Exception {
        VoucherBreakdown coupon = new VoucherBreakdown();
        coupon.setCouponId(LARGE_ID);
        coupon.setRequiresClaim(true);
        String couponBreakdown = mapper.writeValueAsString(Collections.singletonList(coupon));
        JsonNode couponId = mapper.readTree(couponBreakdown).get(0).get("coupon_id");
        assertTrue(couponId.isTextual());

        ClaimBatchRequest claim = mapper.readValue("{\"coupon_ids\":[" + couponId + "]}", ClaimBatchRequest.class);
        VoucherBreakdown savedCoupon = JSONUtil.toList(JSONUtil.parseArray(couponBreakdown), VoucherBreakdown.class).get(0);
        assertEquals(Collections.singletonList(LARGE_ID), claim.getCouponIds());
        assertEquals(LARGE_ID, savedCoupon.getCouponId().longValue());

        ClaimBatchResponse batch = new ClaimBatchResponse();
        batch.setBatchId(LARGE_ID);
        assertEquals(Long.toString(LARGE_ID), mapper.valueToTree(batch).get("batch_id").textValue());
        batch.setBatchId(103L);
        assertEquals(103L, mapper.valueToTree(batch).get("batch_id").longValue());
    }
}
