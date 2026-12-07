package com.hmdp.service.impl;

import com.hmdp.controller.CouponClaimBatchController;
import com.hmdp.dto.ClaimBatchRequest;
import com.hmdp.dto.ClaimBatchResponse;
import com.hmdp.dto.QuoteDiff;
import com.hmdp.dto.QuoteRequest;
import com.hmdp.dto.QuoteResponse;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.CouponActivity;
import com.hmdp.entity.GroupOffer;
import com.hmdp.mapper.CheckoutQuoteMapper;
import com.hmdp.mapper.CouponActivityMapper;
import com.hmdp.mapper.GroupOfferMapper;
import com.hmdp.service.IClaimBatchProcessor;
import com.hmdp.service.ICouponClaimBatchService;
import com.hmdp.service.IQuoteService;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.amqp.support.converter.SimpleMessageConverter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = QuoteRequoteIntegrationTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "debug=false")
@Transactional
class QuoteRequoteIntegrationTest {

    @Configuration
    @EnableAutoConfiguration
    @MapperScan("com.hmdp.mapper")
    @Import({QuoteServiceImpl.class, GroupServiceImpl.class, CouponActivityServiceImpl.class,
            UserCouponServiceImpl.class, CouponClaimBatchServiceImpl.class, CouponClaimServiceImpl.class,
            ClaimBatchProcessorImpl.class, CouponClaimBatchController.class})
    static class TestConfig {
        @Bean
        Clock businessClock() {
            return Clock.fixed(Instant.parse("2026-11-27T06:00:00Z"), ZoneId.of("Asia/Shanghai"));
        }

        @Bean
        MessageConverter rabbitMessageConverter() {
            return new SimpleMessageConverter();
        }
    }

    @Autowired private IQuoteService quoteService;
    @Autowired private ICouponClaimBatchService batchService;
    @Autowired private IClaimBatchProcessor processor;
    @Autowired private CouponClaimBatchController controller;
    @Autowired private CheckoutQuoteMapper quoteMapper;
    @Autowired private CouponActivityMapper activityMapper;
    @Autowired private GroupOfferMapper offerMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;

    private Long userId;
    private Long offerId;
    private Long merchantCouponId;
    private Long platformCouponId;

    @BeforeEach
    void createOfferAndCoupons() {
        userId = jdbc.queryForObject("SELECT MIN(id) FROM tb_user", Long.class);
        Long shopId = jdbc.queryForObject("SELECT MIN(id) FROM tb_shop", Long.class);
        GroupOffer offer = new GroupOffer().setShopId(shopId).setTitle("重报价测试套餐")
                .setPriceCents(28000L).setServesPeople(2).setStatus(1).setPriceVersion(1);
        assertEquals(1, offerMapper.insert(offer));
        offerId = offer.getId();
        merchantCouponId = insertCoupon("MERCHANT_FIXED", 1000L);
        platformCouponId = insertCoupon("PLATFORM_FIXED", 2000L);
    }

    @Test
    void quoteUsesExclusiveGroupsFromDatabaseToFindCheapestCombination() {
        Long largerMerchantCouponId = insertCoupon("MERCHANT_FIXED", 3000L);
        jdbc.update("UPDATE tb_coupon_activity SET discount_cents=2000 WHERE id=?", merchantCouponId);
        jdbc.update("UPDATE tb_coupon_activity SET exclusive_group='G1' WHERE id IN (?,?)",
                largerMerchantCouponId, platformCouponId);

        QuoteResponse quote = createQuote();

        assertEquals(24000L, quote.getOrderPayableCents());
        assertEquals(Arrays.asList(merchantCouponId, platformCouponId), quote.getCouponBreakdown()
                .stream().map(coupon -> coupon.getCouponId()).collect(Collectors.toList()));

        Long batchId = submitBatch(quote);
        assertEquals(true, processor.processBatch(batchId).getSuccess());
        QuoteDiff diff = requote(batchId);
        assertEquals(24000L, diff.getNewQuote().getOrderPayableCents());
        assertEquals(0L, diff.getPayableDeltaCents());
    }

    @Test
    void quotesAndRequotesFourStagesUsingTheStoredPercentageRate() {
        Long percentageCouponId = insertCoupon("MERCHANT_PERCENT", 0L);
        Long voucherCouponId = insertCoupon("VOUCHER_FIXED", 500L);
        jdbc.update("UPDATE tb_coupon_activity SET discount_rate_bps=1250 WHERE id=?", percentageCouponId);
        jdbc.update("UPDATE tb_group_offer SET price_cents=28005 WHERE id=?", offerId);

        QuoteResponse quote = createQuote();

        assertEquals(21005L, quote.getOrderPayableCents());
        assertEquals(Arrays.asList(percentageCouponId, merchantCouponId, platformCouponId, voucherCouponId),
                quote.getCouponBreakdown().stream().map(coupon -> coupon.getCouponId()).collect(Collectors.toList()));
        assertEquals(Arrays.asList(3500L, 1000L, 2000L, 500L),
                quote.getCouponBreakdown().stream().map(coupon -> coupon.getDiscountCents()).collect(Collectors.toList()));

        Long batchId = submitBatch(quote);
        assertEquals(true, processor.processBatch(batchId).getSuccess());
        QuoteDiff diff = requote(batchId);
        assertEquals(21005L, diff.getNewQuote().getOrderPayableCents());
        assertEquals(4, diff.getNewQuote().getCouponBreakdown().size());
        assertEquals(0L, diff.getPayableDeltaCents());
    }

    @Test
    void persistsHeuristicQuoteModeAndRecalculatesModeAfterClaim() {
        // 已有两张券，再加十五张可领券，首次报价超过精确候选数上限。
        for (int index = 0; index < 15; index++) {
            insertCoupon("MERCHANT_FIXED", 900L);
        }

        QuoteResponse quote = createQuote();

        assertEquals(25000L, quote.getOrderPayableCents());
        assertEquals("heuristic", quote.getOptimality());
        assertEquals("heuristic", quoteMapper.selectById(quote.getQuoteId()).getOptimality());

        Long batchId = submitBatch(quote);
        assertEquals(true, processor.processBatch(batchId).getSuccess());
        QuoteDiff diff = requote(batchId);
        assertEquals("heuristic", diff.getPreviousQuote().getOptimality());
        assertEquals("exact", diff.getNewQuote().getOptimality());
        assertEquals("exact", quoteMapper.selectById(diff.getNewQuote().getQuoteId()).getOptimality());
        assertEquals(25000L, diff.getNewQuote().getOrderPayableCents());
    }

    @Test
    void partialClaimRequotesFromWalletAndExplainsSoldOutThroughHttp() throws Exception {
        QuoteResponse previous = createQuote();
        assertEquals(25000L, previous.getOrderPayableCents());
        jdbc.update("UPDATE tb_coupon_activity SET stock=0 WHERE id=?", platformCouponId);
        Long batchId = submitBatch(previous);
        assertEquals(true, processor.processBatch(batchId).getSuccess());
        ClaimBatchResponse batch = (ClaimBatchResponse) batchService.getBatch(batchId, userId).getData();
        assertEquals("partial", batch.getStatus());
        assertEquals(0, activityMapper.selectById(merchantCouponId).getStock());

        // 补库存后仍按实际券包计算，售罄原因来自领取时保存的明细。
        jdbc.update("UPDATE tb_coupon_activity SET stock=3 WHERE id=?", platformCouponId);
        UserDTO loggedInUser = new UserDTO();
        loggedInUser.setId(userId);
        UserHolder.saveUser(loggedInUser);
        try {
            MockMvcBuilders.standaloneSetup(controller).build()
                    .perform(post("/coupon-claim-batches/{id}/requote", batchId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.data.previous_quote.order_payable_cents").value(25000))
                    .andExpect(jsonPath("$.data.previous_quote.optimality").value("exact"))
                    .andExpect(jsonPath("$.data.new_quote.order_payable_cents").value(27000))
                    .andExpect(jsonPath("$.data.new_quote.optimality").value("exact"))
                    .andExpect(jsonPath("$.data.payable_delta_cents").value(2000))
                    .andExpect(jsonPath("$.data.new_quote.coupon_breakdown.length()").value(1))
                    .andExpect(jsonPath("$.data.new_quote.coupon_breakdown[0].requires_claim").value(false))
                    .andExpect(jsonPath("$.data.changes[0].code").value("COUPON_SOLD_OUT"))
                    .andExpect(jsonPath("$.data.changes[0].previous_discount_cents").value(2000))
                    .andExpect(jsonPath("$.data.changes[0].new_discount_cents").value(0));
        } finally {
            UserHolder.removeUser();
        }

        QuoteDiff diff = requote(batchId);
        assertNotEquals(previous.getQuoteId(), diff.getNewQuote().getQuoteId());
        assertEquals(27000L, quoteMapper.selectById(diff.getNewQuote().getQuoteId()).getOrderPayableCents());
        assertEquals(25000L, quoteMapper.selectById(previous.getQuoteId()).getOrderPayableCents());
        assertEquals(3, activityMapper.selectById(platformCouponId).getStock());
    }

    @Test
    void expiryAloneKeepsAmountWithBothCouponsInWallet() {
        QuoteResponse previous = createQuote();
        Long batchId = submitBatch(previous);
        assertEquals(true, processor.processBatch(batchId).getSuccess());
        LocalDateTime now = LocalDateTime.now(clock);
        jdbc.update("UPDATE tb_checkout_quote SET created_at=?, expires_at=? WHERE quote_id=?",
                now.minusMinutes(5), now, previous.getQuoteId());

        QuoteDiff diff = requote(batchId);
        assertEquals(25000L, diff.getNewQuote().getOrderPayableCents());
        assertEquals(0L, diff.getPayableDeltaCents());
        assertEquals(Arrays.asList(merchantCouponId, platformCouponId), diff.getNewQuote().getCouponBreakdown()
                .stream().map(coupon -> coupon.getCouponId()).collect(Collectors.toList()));
        assertEquals(Collections.singletonList("QUOTE_EXPIRED"), reasonCodes(diff));
        assertEquals(now.plusMinutes(5), diff.getNewQuote().getExpiresAt().toLocalDateTime());
    }

    @Test
    void changesInCurrentPriceAndRuleAreReported() {
        Long batchId = submitBatch(createQuote());
        assertEquals(true, processor.processBatch(batchId).getSuccess());
        jdbc.update("UPDATE tb_group_offer SET price_cents=30000, price_version=2 WHERE id=?", offerId);
        jdbc.update("UPDATE tb_coupon_activity SET discount_cents=1500, rule_version=2 WHERE id=?", platformCouponId);

        QuoteDiff diff = requote(batchId);
        assertEquals(30000L, diff.getNewQuote().getOriginalAmountCents());
        assertEquals(27500L, diff.getNewQuote().getOrderPayableCents());
        assertEquals(Arrays.asList("PRICE_CHANGED", "RULE_CHANGED"), reasonCodes(diff));
        assertEquals(platformCouponId, diff.getChanges().get(1).getCouponId());
    }

    @Test
    void usedCouponAndCouponOutsideOfferScopeGiveZeroDiscount() {
        Long batchId = submitBatch(createQuote());
        assertEquals(true, processor.processBatch(batchId).getSuccess());
        jdbc.update("UPDATE tb_user_coupon SET status='USED' WHERE user_id=? AND coupon_activity_id=?", userId, merchantCouponId);
        jdbc.update("DELETE FROM tb_coupon_scope WHERE coupon_activity_id=? AND offer_id=?", platformCouponId, offerId);

        QuoteDiff diff = requote(batchId);
        assertEquals(28000L, diff.getNewQuote().getOrderPayableCents());
        assertTrue(diff.getNewQuote().getCouponBreakdown().isEmpty());
    }

    @Test
    void pendingBatchAndAnotherUsersBatchCannotBeRequoted() {
        Long batchId = submitBatch(createQuote());
        Result pending = quoteService.requoteAfterClaim(batchId, userId);
        assertEquals(false, pending.getSuccess());
        assertEquals("领券批次正在处理，请稍后重试", pending.getErrorMsg());
        Result unauthorized = quoteService.requoteAfterClaim(batchId, userId + 1);
        assertEquals(false, unauthorized.getSuccess());
        assertEquals("批次不存在", unauthorized.getErrorMsg());
    }

    private Long insertCoupon(String stage, long discount) {
        LocalDateTime now = LocalDateTime.now(clock);
        CouponActivity coupon = new CouponActivity();
        coupon.setTitle("重报价测试券 " + stage);
        coupon.setDiscountStage(stage);
        coupon.setMinSpendCents(20000L);
        coupon.setDiscountCents(discount);
        coupon.setStock(1);
        coupon.setStartsAt(now.minusDays(1));
        coupon.setEndsAt(now.plusDays(1));
        coupon.setStatus(1);
        coupon.setRuleVersion(1);
        assertEquals(1, activityMapper.insert(coupon));
        jdbc.update("INSERT INTO tb_coupon_scope (coupon_activity_id, offer_id) VALUES (?,?)", coupon.getId(), offerId);
        return coupon.getId();
    }

    private QuoteResponse createQuote() {
        QuoteRequest request = new QuoteRequest();
        request.setOfferId(offerId);
        request.setQuantity(1);
        Result result = quoteService.createQuote(request, userId);
        assertEquals(true, result.getSuccess(), result.getErrorMsg());
        return (QuoteResponse) result.getData();
    }

    private Long submitBatch(QuoteResponse previous) {
        ClaimBatchRequest request = new ClaimBatchRequest();
        request.setRequestId(UUID.randomUUID().toString());
        request.setQuoteId(previous.getQuoteId());
        request.setCouponIds(previous.getCouponBreakdown().stream()
                .map(coupon -> coupon.getCouponId()).collect(Collectors.toList()));
        Result result = batchService.submitBatch(request, userId);
        assertEquals(true, result.getSuccess(), result.getErrorMsg());
        return ((ClaimBatchResponse) result.getData()).getBatchId();
    }

    private QuoteDiff requote(Long batchId) {
        Result result = quoteService.requoteAfterClaim(batchId, userId);
        assertEquals(true, result.getSuccess(), result.getErrorMsg());
        return (QuoteDiff) result.getData();
    }

    private List<String> reasonCodes(QuoteDiff diff) {
        return diff.getChanges().stream().map(QuoteDiff.Change::getCode).collect(Collectors.toList());
    }
}
