package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.entity.CheckoutQuote;
import com.hmdp.entity.CouponActivity;
import com.hmdp.entity.CouponClaimBatch;
import com.hmdp.entity.CouponClaimItem;
import com.hmdp.entity.UserCoupon;
import com.hmdp.mapper.CheckoutQuoteMapper;
import com.hmdp.mapper.CouponActivityMapper;
import com.hmdp.mapper.CouponClaimBatchMapper;
import com.hmdp.mapper.CouponClaimItemMapper;
import com.hmdp.mapper.UserCouponMapper;
import com.hmdp.service.ICouponClaimService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

@SpringBootTest
class CouponClaimServiceTest {

    @Autowired
    private ICouponClaimService claimService;

    @Autowired
    private CouponActivityMapper activityMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserCouponMapper userCouponMapper;

    @Autowired
    private CheckoutQuoteMapper quoteMapper;

    @Autowired
    private CouponClaimBatchMapper batchMapper;

    @Autowired
    private CouponClaimItemMapper itemMapper;

    private final List<String> testQuoteIds = new ArrayList<>();

    @Test
    void canReadDemoCoupon() {
        assertNotNull(claimService);
        assertNotNull(activityMapper.selectById(2L));
    }

    @Test
    @Transactional
    void firstClaimDeductsOneFromStock() {
        CouponActivity activity = insertTestActivity(2);
        Long userId = existingUserId();

        Long claimItemId = insertClaimItem(userId, activity.getId());
        Result result = claimService.claimOne(userId, activity.getId(), claimItemId);

        assertEquals(Boolean.TRUE, result.getSuccess());
        assertEquals(Integer.valueOf(1),
                activityMapper.selectById(activity.getId()).getStock());

        Long userCouponId = (Long) result.getData();
        UserCoupon saved = userCouponMapper.selectById(userCouponId);

        assertNotNull(saved);
        assertEquals(userId, saved.getUserId());
        assertEquals(activity.getId(), saved.getCouponActivityId());
        assertEquals("AVAILABLE", saved.getStatus());

        CouponClaimItem completed = itemMapper.selectById(claimItemId);
        assertEquals("succeeded", completed.getStatus());
        assertEquals(userCouponId, completed.getUserCouponId());
        assertEquals(userCouponId, claimService.claimOne(userId, activity.getId(), claimItemId).getData());
        assertEquals(Integer.valueOf(1), activityMapper.selectById(activity.getId()).getStock());
    }

    @Test
    void duplicateClaimRollsBackStock() {
        Long userId = existingUserId();
        Long activityId = insertTestActivity(2).getId();
        try {
            Long firstItemId = insertClaimItem(userId, activityId);
            Long secondItemId = insertClaimItem(userId, activityId);
            Result firstClaim = claimService.claimOne(userId, activityId, firstItemId);
            assertEquals(Boolean.TRUE, firstClaim.getSuccess());
            assertEquals(Integer.valueOf(1), activityMapper.selectById(activityId).getStock());

            // 两次调用各自开启事务，第二次失败后检查业务事务是否已回滚。
            assertThrows(DuplicateKeyException.class,
                    () -> claimService.claimOne(userId, activityId, secondItemId));
            assertEquals(Integer.valueOf(1), activityMapper.selectById(activityId).getStock());
            assertEquals("pending", itemMapper.selectById(secondItemId).getStatus());

            assertOneWalletRecord(activityId);
            UserCoupon saved = userCouponMapper.selectById((Long) firstClaim.getData());
            assertNotNull(saved);
            assertEquals(firstItemId, saved.getSourceId());
        } finally {
            cleanTestActivity(activityId);
        }
    }

    @Test
    void concurrentClaimsForLastCouponOnlyOneSucceeds() throws Exception {
        List<Long> users = jdbcTemplate.queryForList("SELECT id FROM tb_user ORDER BY id LIMIT 2", Long.class);
        assertEquals(2, users.size());
        Long firstUserId = users.get(0);
        Long secondUserId = users.get(1);
        Long activityId = insertTestActivity(1).getId();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Long firstItemId = insertClaimItem(firstUserId, activityId);
            Long secondItemId = insertClaimItem(secondUserId, activityId);
            Future<Result> first = pool.submit(() -> {
                ready.countDown();
                start.await();
                return claimService.claimOne(firstUserId, activityId, firstItemId);
            });
            Future<Result> second = pool.submit(() -> {
                ready.countDown();
                start.await();
                return claimService.claimOne(secondUserId, activityId, secondItemId);
            });

            // 两个线程就位后一起放行，各自通过 Spring 代理开启领券事务。
            assertTrue(ready.await(10, TimeUnit.SECONDS), "两个领取任务应在超时前就位");
            start.countDown();

            Result firstResult = first.get(10, TimeUnit.SECONDS);
            Result secondResult = second.get(10, TimeUnit.SECONDS);
            long successCount = Stream.of(firstResult, secondResult)
                    .filter(result -> Boolean.TRUE.equals(result.getSuccess()))
                    .count();
            assertEquals(1L, successCount);
            assertEquals(Integer.valueOf(0), activityMapper.selectById(activityId).getStock());
            assertOneWalletRecord(activityId);
        } finally {
            pool.shutdownNow();
            // 领取事务结束后再清理，避免测试线程还在写这份数据。
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "领取任务应在清理数据前结束");
            cleanTestActivity(activityId);
        }
    }

    private CouponActivity insertTestActivity(int stock) {
        CouponActivity activity = activityMapper.selectById(2L);
        assertNotNull(activity);
        activity.setId(null);  // 让 MySQL 为测试活动生成新 ID
        activity.setTitle("领券测试活动");
        activity.setStock(stock);
        activity.setStatus(1);
        LocalDateTime now = LocalDateTime.now();
        activity.setStartsAt(now.minusDays(1));
        activity.setEndsAt(now.plusDays(1));
        assertEquals(1, activityMapper.insert(activity));
        assertNotNull(activity.getId());
        return activity;
    }

    private Long existingUserId() {
        Long userId = jdbcTemplate.queryForObject("SELECT MIN(id) FROM tb_user", Long.class);
        assertNotNull(userId);
        return userId;
    }

    private Long insertClaimItem(Long userId, Long activityId) {
        LocalDateTime now = LocalDateTime.now().withNano(0);
        String quoteId = UUID.randomUUID().toString();
        testQuoteIds.add(quoteId);

        CheckoutQuote quote = new CheckoutQuote();
        quote.setQuoteId(quoteId);
        quote.setUserId(userId);
        quote.setOfferId(101L);
        quote.setQuantity(1);
        quote.setUnitPriceCents(28000L);
        quote.setPriceVersion(1);
        quote.setOriginalAmountCents(28000L);
        quote.setOrderPayableCents(25000L);
        quote.setTotalCashOutlayCents(25000L);
        quote.setCouponBreakdown("[]");
        quote.setCreatedAt(now);
        quote.setExpiresAt(now.plusMinutes(5));
        assertEquals(1, quoteMapper.insert(quote));

        CouponClaimBatch batch = new CouponClaimBatch();
        batch.setUserId(userId);
        batch.setQuoteId(quoteId);
        batch.setRequestId(UUID.randomUUID().toString());
        batch.setRequestHash("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        batch.setStatus("processing");
        batch.setCreatedAt(now);
        batch.setUpdatedAt(now);
        assertEquals(1, batchMapper.insert(batch));

        CouponClaimItem item = new CouponClaimItem();
        item.setBatchId(batch.getId());
        item.setCouponActivityId(activityId);
        item.setStatus("pending");
        item.setCreatedAt(now);
        item.setUpdatedAt(now);
        assertEquals(1, itemMapper.insert(item));
        assertNotNull(item.getId());
        return item.getId();
    }

    private void assertOneWalletRecord(Long activityId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tb_user_coupon WHERE coupon_activity_id = ?",
                Long.class, activityId);
        assertEquals(Long.valueOf(1), count);
    }

    private void cleanTestActivity(Long activityId) {
        // 明细引用券包，先按本次测试生成的报价和活动清理关联记录。
        for (String quoteId : testQuoteIds) {
            jdbcTemplate.update("DELETE i FROM tb_coupon_claim_item i JOIN tb_coupon_claim_batch b"
                    + " ON i.batch_id = b.id WHERE b.quote_id = ?", quoteId);
            jdbcTemplate.update("DELETE FROM tb_coupon_claim_batch WHERE quote_id = ?", quoteId);
            quoteMapper.deleteById(quoteId);
        }
        jdbcTemplate.update("DELETE FROM tb_user_coupon WHERE coupon_activity_id = ?", activityId);
        activityMapper.deleteById(activityId);
    }
}
