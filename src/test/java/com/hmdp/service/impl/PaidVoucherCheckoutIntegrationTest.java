package com.hmdp.service.impl;

import com.hmdp.config.PaidCouponRecoveryRunner;
import com.hmdp.controller.CheckoutController;
import com.hmdp.controller.VoucherOrderController;
import com.hmdp.dto.ClaimBatchRequest;
import com.hmdp.dto.QuoteDiff;
import com.hmdp.dto.QuoteRequest;
import com.hmdp.dto.QuoteResponse;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.dto.VoucherBreakdown;
import com.hmdp.dto.VoucherPaymentReceipt;
import com.hmdp.entity.CouponActivity;
import com.hmdp.entity.GroupOffer;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.UserCoupon;
import com.hmdp.entity.Voucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.entity.VoucherPaymentEvent;
import com.hmdp.mapper.CouponActivityMapper;
import com.hmdp.mapper.GroupOfferMapper;
import com.hmdp.mapper.SeckillVoucherMapper;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.mapper.VoucherPaymentEventMapper;
import com.hmdp.payment.LocalVoucherPaymentAdapter;
import com.hmdp.service.ICouponClaimBatchService;
import com.hmdp.service.IPaidCouponFulfillmentService;
import com.hmdp.service.IQuoteService;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.IVoucherPaymentService;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = PaidVoucherCheckoutIntegrationTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"debug=false", "hmdp.payment.mock-enabled=true"})
class PaidVoucherCheckoutIntegrationTest {
    @Configuration
    @Import({QuoteRequoteIntegrationTest.TestConfig.class, VoucherOrderTxService.class,
            SeckillVoucherServiceImpl.class, VoucherPaymentServiceImpl.class, PaidCouponFulfillmentServiceImpl.class,
            LocalVoucherPaymentAdapter.class, VoucherOrderController.class, CheckoutController.class})
    static class TestConfig {
        @Bean
        TestWriteFailures testWriteFailures() {
            return new TestWriteFailures();
        }

        @Bean
        PaidCouponRecoveryRunner paidCouponRecoveryRunner(VoucherPaymentEventMapper paymentMapper,
                                                          IPaidCouponFulfillmentService fulfillmentService) {
            return new PaidCouponRecoveryRunner(paymentMapper, fulfillmentService) {
                @Override
                public void run(ApplicationArguments args) {
                    // 共享开发数据库里的非测试待处理事件留给正常应用启动处理。
                }
            };
        }
    }

    @Intercepts(@Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class}))
    static class TestWriteFailures implements Interceptor {
        private long failedPaymentOrder;
        private long failedWalletOrder;

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            Object entity = invocation.getArgs()[1];
            if (entity instanceof VoucherPaymentEvent
                    && Long.valueOf(failedPaymentOrder).equals(((VoucherPaymentEvent) entity).getOrderId())) {
                throw new IllegalStateException("模拟支付事件写入失败");
            }
            if (entity instanceof UserCoupon
                    && Long.valueOf(failedWalletOrder).equals(((UserCoupon) entity).getSourceId())) {
                failedWalletOrder = 0;
                throw new IllegalStateException("模拟券包写入失败");
            }
            return invocation.proceed();
        }
    }

    @MockBean private RedisIdWorker redisIdWorker;
    @MockBean private IVoucherOrderService voucherOrderService;
    @Autowired private VoucherPaymentEventMapper paymentMapper;
    @Autowired private TestWriteFailures writeFailures;
    @Autowired private IVoucherPaymentService paymentService;
    @Autowired private IPaidCouponFulfillmentService fulfillmentService;
    @Autowired private VoucherOrderTxService orderService;
    @Autowired private IQuoteService quoteService;
    @Autowired private ICouponClaimBatchService claimBatchService;
    @Autowired private VoucherOrderController orderController;
    @Autowired private CheckoutController checkoutController;
    @Autowired private VoucherOrderMapper orderMapper;
    @Autowired private VoucherMapper voucherMapper;
    @Autowired private SeckillVoucherMapper seckillMapper;
    @Autowired private GroupOfferMapper offerMapper;
    @Autowired private CouponActivityMapper activityMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Clock clock;

    private final List<Long> offerIds = new ArrayList<>();
    private final List<Long> activityIds = new ArrayList<>();
    private final List<Long> voucherIds = new ArrayList<>();
    private final List<Long> orderIds = new ArrayList<>();
    private long shopId;
    private long userId;
    private long otherUserId;
    private long offerId;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        shopId = jdbc.queryForObject("SELECT MIN(id) FROM tb_shop", Long.class);
        userId = jdbc.queryForObject("SELECT MIN(id) FROM tb_user", Long.class);
        otherUserId = jdbc.queryForObject("SELECT MAX(id) FROM tb_user", Long.class);
        offerId = createOffer(28000L);
        mvc = MockMvcBuilders.standaloneSetup(orderController, checkoutController).build();
        useUser(userId);
    }

    @AfterEach
    void tearDown() {
        UserHolder.removeUser();
        writeFailures.failedPaymentOrder = 0;
        writeFailures.failedWalletOrder = 0;
        for (Long orderId : orderIds) {
            jdbc.update("DELETE FROM tb_voucher_payment_event WHERE order_id=?", orderId);
            jdbc.update("DELETE FROM tb_user_coupon WHERE source_type='seckill_order' AND source_id=?", orderId);
            jdbc.update("DELETE FROM tb_voucher_order WHERE id=?", orderId);
        }
        for (Long id : activityIds) {
            jdbc.update("DELETE FROM tb_user_coupon WHERE coupon_activity_id=?", id);
            jdbc.update("DELETE FROM tb_coupon_scope WHERE coupon_activity_id=?", id);
            activityMapper.deleteById(id);
        }
        for (Long id : offerIds) {
            jdbc.update("DELETE FROM tb_checkout_quote WHERE offer_id=?", id);
            offerMapper.deleteById(id);
        }
        for (Long id : voucherIds) {
            seckillMapper.deleteById(id);
            voucherMapper.deleteById(id);
        }
    }

    @Test
    void checkoutQuotesPurchaseThenVerifiesOnlyTheArrivedCoupon() throws Exception {
        long voucherId = createVoucher(4500L, 6000L);
        long activityId = createActivity(offerId, voucherId, 6000L, "VOUCHER_FIXED");
        QuoteResponse initial = quote(offerId);
        assertEquals(22000L, initial.getOrderPayableCents());
        assertEquals(4500L, initial.getPurchaseCostCents());
        assertEquals(26500L, initial.getTotalCashOutlayCents());
        VoucherBreakdown paid = initial.getCouponBreakdown().get(0);
        assertTrue(paid.isRequiresPurchase());
        assertFalse(paid.getRequiresClaim());
        assertEquals(voucherId, paid.getSeckillVoucherId());
        ClaimBatchRequest claim = new ClaimBatchRequest();
        claim.setQuoteId(initial.getQuoteId());
        claim.setRequestId(UUID.randomUUID().toString());
        claim.setCouponIds(Collections.singletonList(activityId));
        assertFalse(claimBatchService.submitBatch(claim, userId).getSuccess());

        long orderId = createOrder(voucherId);
        VoucherOrder unpaid = orderMapper.selectById(orderId);
        assertEquals(4500L, unpaid.getPayableAmountCents());
        assertEquals(1, unpaid.getStatus());
        assertNull(unpaid.getPayTime());
        assertNull(paymentMapper.selectById(orderId));
        assertEquals(0, issuedCount(orderId));
        assertEquals(28000L, ((QuoteDiff) quoteService.verifyQuote(initial.getQuoteId(), userId).getData())
                .getNewQuote().getOrderPayableCents());

        jdbc.update("UPDATE tb_voucher SET pay_value=4700 WHERE id=?", voucherId);
        QuoteResponse pending = quote(offerId);
        assertEquals(4500L, pending.getPurchaseCostCents());
        assertEquals(Long.toString(orderId), pending.getCouponBreakdown().get(0).getPendingOrderId());
        useUser(otherUserId);
        mvc.perform(post("/voucher-order/{order}/mock-pay", orderId))
                .andExpect(jsonPath("$.success").value(false));
        assertNull(paymentMapper.selectById(orderId));
        useUser(userId);
        mvc.perform(post("/voucher-order/{order}/mock-pay", orderId))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.paid_amount_cents").value(4500));
        assertEquals(2, orderMapper.selectById(orderId).getStatus());
        assertEquals(1, issuedCount(orderId));
        assertNotNull(paymentMapper.selectById(orderId).getFulfilledAt());
        assertEquals(0, seckillMapper.selectById(voucherId).getStock());

        useUser(otherUserId);
        mvc.perform(post("/checkout/quotes/{id}/verify", initial.getQuoteId()))
                .andExpect(jsonPath("$.success").value(false));
        useUser(userId);
        mvc.perform(post("/checkout/quotes/{id}/verify", initial.getQuoteId()))
                .andExpect(jsonPath("$.data.previous_quote.total_cash_outlay_cents").value(26500))
                .andExpect(jsonPath("$.data.new_quote.offer_id").value(offerId))
                .andExpect(jsonPath("$.data.new_quote.total_cash_outlay_cents").value(22000))
                .andExpect(jsonPath("$.data.new_quote.purchase_cost_cents").value(0))
                .andExpect(jsonPath("$.data.changes[0].code").value("COUPON_PURCHASE_COMPLETED"));
        assertFalse(quote(offerId).getCouponBreakdown().get(0).isRequiresPurchase());
        jdbc.update("UPDATE tb_user_coupon SET status='USED' WHERE source_type='seckill_order' AND source_id=?", orderId);
        assertTrue(quote(offerId).getCouponBreakdown().isEmpty());
    }

    @Test
    void paymentValidatesAmountAndRollsBackWhenEventCannotBeSaved() {
        long voucherId = createVoucher(4500L, 6000L);
        createActivity(offerId, voucherId, 6000L, "VOUCHER_FIXED");
        long orderId = createOrder(voucherId);
        assertFalse(paymentService.confirmPayment(orderId, userId, 6000L).getSuccess());
        assertEquals(1, orderMapper.selectById(orderId).getStatus());
        assertNull(paymentMapper.selectById(orderId));

        writeFailures.failedPaymentOrder = orderId;
        assertThrows(RuntimeException.class, () -> paymentService.confirmPayment(orderId, userId, 4500L));
        assertEquals(1, orderMapper.selectById(orderId).getStatus());
        assertNull(orderMapper.selectById(orderId).getPayTime());
        assertNull(paymentMapper.selectById(orderId));
        assertEquals(0, issuedCount(orderId));
    }

    @Test
    void concurrentConfirmationReturnsTheSameReceiptAndIssuesOnlyOneCoupon() throws Exception {
        long voucherId = createVoucher(4500L, 6000L);
        createActivity(offerId, voucherId, 6000L, "VOUCHER_FIXED");
        long orderId = createOrder(voucherId);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<Result> first = workers.submit(() -> paymentService.confirmPayment(orderId, userId, 4500L));
            Future<Result> second = workers.submit(() -> paymentService.confirmPayment(orderId, userId, 4500L));
            Result firstResult = first.get(10, TimeUnit.SECONDS);
            Result secondResult = second.get(10, TimeUnit.SECONDS);
            assertTrue(firstResult.getSuccess());
            assertTrue(secondResult.getSuccess());
            assertEquals(firstResult.getData(), secondResult.getData());
            VoucherPaymentReceipt receipt = (VoucherPaymentReceipt) firstResult.getData();
            assertEquals(receipt.getPaidAt(), orderMapper.selectById(orderId).getPayTime());
            assertEquals(receipt.getPaymentReference(), paymentMapper.selectById(orderId).getPaymentReference());
            assertEquals(1, issuedCount(orderId));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void startupRecoveryFulfillsDurablePaymentAfterWalletFailure() {
        long voucherId = createVoucher(4500L, 6000L);
        createActivity(offerId, voucherId, 6000L, "VOUCHER_FIXED");
        long orderId = createOrder(voucherId);
        writeFailures.failedWalletOrder = orderId;

        assertTrue(paymentService.confirmPayment(orderId, userId, 4500L).getSuccess());
        assertEquals(2, orderMapper.selectById(orderId).getStatus());
        VoucherPaymentEvent pending = paymentMapper.selectById(orderId);
        assertNotNull(pending);
        assertNull(pending.getFulfilledAt());
        assertEquals(0, issuedCount(orderId));

        // 仅把本用例从真实库读到的待处理事件交给启动恢复器。
        VoucherPaymentEventMapper pendingReader = mock(VoucherPaymentEventMapper.class);
        when(pendingReader.selectList(any())).thenReturn(Collections.singletonList(pending))
                .thenReturn(Collections.emptyList());
        new PaidCouponRecoveryRunner(pendingReader, fulfillmentService).run(null);
        fulfillmentService.fulfill(orderId);
        assertEquals(1, issuedCount(orderId));
        assertNotNull(paymentMapper.selectById(orderId).getUserCouponId());
        assertNotNull(paymentMapper.selectById(orderId).getFulfilledAt());
    }

    @Test
    void comparisonUsesTotalCashAndKeepsPackageScopesIndependent() throws Exception {
        long otherOfferId = createOffer(25000L);
        long bigVoucherId = createVoucher(9000L, 10000L);
        createActivity(offerId, bigVoucherId, 10000L, "VOUCHER_FIXED");
        long betterVoucher = createVoucher(4500L, 6000L);
        long betterActivity = createActivity(offerId, betterVoucher, 6000L, "VOUCHER_FIXED");
        createActivity(otherOfferId, null, 2000L, "MERCHANT_FIXED");

        mvc.perform(post("/checkout/quotes/compare").contentType(MediaType.APPLICATION_JSON)
                        .content("[{\"offer_id\":" + offerId + ",\"quantity\":1},"
                                + "{\"offer_id\":" + otherOfferId + ",\"quantity\":1}]"))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].quote.total_cash_outlay_cents").value(26500))
                .andExpect(jsonPath("$.data[0].quote.coupon_breakdown[0].coupon_id").value(betterActivity))
                .andExpect(jsonPath("$.data[1].quote.total_cash_outlay_cents").value(23000))
                .andExpect(jsonPath("$.data[1].quote.coupon_breakdown[0].requires_claim").value(true));
    }

    @Test
    void quoteCombinesOwnedFreeAndPaidCandidatesButVerificationUsesOnlyTheWallet() {
        long ownedActivityId = createActivity(offerId, null, 1000L, "MERCHANT_FIXED");
        jdbc.update("INSERT INTO tb_user_coupon (user_id,coupon_activity_id,status,source_type,source_id,created_at) "
                + "VALUES (?,?,'AVAILABLE','claim_item',?,?)", userId, ownedActivityId, ownedActivityId,
                LocalDateTime.now(clock));
        jdbc.update("UPDATE tb_coupon_activity SET stock=0 WHERE id=?", ownedActivityId);
        createActivity(offerId, null, 2000L, "PLATFORM_FIXED");
        long voucherId = createVoucher(4500L, 6000L);
        createActivity(offerId, voucherId, 6000L, "VOUCHER_FIXED");

        QuoteResponse quote = quote(offerId);
        assertEquals(23500L, quote.getTotalCashOutlayCents());
        List<VoucherBreakdown> breakdown = quote.getCouponBreakdown();
        assertEquals(3, breakdown.size());
        assertEquals(ownedActivityId, breakdown.get(0).getCouponId());
        assertFalse(breakdown.get(0).getRequiresClaim());
        assertTrue(breakdown.get(1).getRequiresClaim());
        assertTrue(breakdown.get(2).isRequiresPurchase());

        QuoteDiff verified = (QuoteDiff) quoteService.verifyQuote(quote.getQuoteId(), userId).getData();
        assertEquals(27000L, verified.getNewQuote().getOrderPayableCents());
        assertEquals(1, verified.getNewQuote().getCouponBreakdown().size());
    }

    private void useUser(long id) {
        UserDTO user = new UserDTO();
        user.setId(id);
        UserHolder.saveUser(user);
    }

    private long createOffer(long price) {
        GroupOffer offer = new GroupOffer().setShopId(shopId).setTitle("付费券验收套餐")
                .setPriceCents(price).setServesPeople(2).setStatus(1).setPriceVersion(1);
        assertEquals(1, offerMapper.insert(offer));
        offerIds.add(offer.getId());
        return offer.getId();
    }

    private long createVoucher(long price, long discount) {
        Voucher voucher = new Voucher().setShopId(shopId).setTitle("付费券验收数据")
                .setPayValue(price).setActualValue(discount).setStatus(1).setType(1);
        assertEquals(1, voucherMapper.insert(voucher));
        voucherIds.add(voucher.getId());
        LocalDateTime now = LocalDateTime.now(clock);
        assertEquals(1, seckillMapper.insert(new SeckillVoucher().setVoucherId(voucher.getId()).setStock(1)
                .setBeginTime(now.minusDays(1)).setEndTime(now.plusDays(1))));
        return voucher.getId();
    }

    private long createActivity(long forOffer, Long voucherId, long discount, String stage) {
        CouponActivity activity = new CouponActivity();
        activity.setTitle("付费券验收规则");
        activity.setSeckillVoucherId(voucherId);
        activity.setDiscountStage(stage);
        activity.setMinSpendCents(0L);
        activity.setDiscountCents(discount);
        activity.setStock(voucherId == null ? 1 : 0);
        activity.setStatus(1);
        activity.setRuleVersion(1);
        LocalDateTime now = LocalDateTime.now(clock);
        activity.setStartsAt(now.minusDays(1));
        activity.setEndsAt(now.plusDays(1));
        assertEquals(1, activityMapper.insert(activity));
        activityIds.add(activity.getId());
        jdbc.update("INSERT INTO tb_coupon_scope (coupon_activity_id, offer_id) VALUES (?,?)", activity.getId(), forOffer);
        return activity.getId();
    }

    private long createOrder(long voucherId) {
        long orderId = ThreadLocalRandom.current().nextLong(1_000_000_000_000L, 2_000_000_000_000L);
        assertTrue(orderService.createVoucherOrder(voucherId, userId, orderId).getSuccess());
        orderIds.add(orderId);
        return orderId;
    }

    private QuoteResponse quote(long forOffer) {
        QuoteRequest request = new QuoteRequest();
        request.setOfferId(forOffer);
        request.setQuantity(1);
        Result result = quoteService.createQuote(request, userId);
        assertTrue(result.getSuccess(), result.getErrorMsg());
        return (QuoteResponse) result.getData();
    }

    private long issuedCount(long orderId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM tb_user_coupon WHERE source_type='seckill_order' AND source_id=?",
                Long.class, orderId);
    }
}
