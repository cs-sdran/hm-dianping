package com.hmdp.service.impl;

import com.hmdp.controller.AssistantShopController;
import com.hmdp.dto.Result;
import com.hmdp.dto.ShopSnapshot;
import com.hmdp.dto.ShopSnapshot.CouponSnapshot;
import com.hmdp.dto.ShopSnapshot.CouponStatus;
import com.hmdp.dto.ShopVerifyRequest;
import com.hmdp.entity.CouponActivity;
import com.hmdp.entity.GroupOffer;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.Shop;
import com.hmdp.entity.ShopBusinessStatus;
import com.hmdp.entity.Voucher;
import com.hmdp.interceptor.LoginInterceptor;
import com.hmdp.interceptor.RefreshTokenInterceptor;
import com.hmdp.mapper.CouponActivityMapper;
import com.hmdp.mapper.GroupOfferMapper;
import com.hmdp.mapper.SeckillVoucherMapper;
import com.hmdp.mapper.ShopBusinessStatusMapper;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.service.IShopService;
import com.hmdp.service.IShopVerificationService;
import com.hmdp.support.IsolatedRedis;
import com.hmdp.utils.RedisConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = ShopVerificationIntegrationTest.TestConfig.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "debug=false")
@Transactional
class ShopVerificationIntegrationTest {

    @Configuration
    @EnableAutoConfiguration
    @MapperScan("com.hmdp.mapper")
    @Import(ShopVerificationServiceImpl.class)
    static class TestConfig {
        @Bean
        Clock businessClock() {
            return Clock.fixed(Instant.parse("2026-12-03T10:00:00Z"), ZoneId.of("Asia/Shanghai"));
        }

        @Bean(destroyMethod = "close")
        IsolatedRedis verificationRedis() throws Exception {
            return new IsolatedRedis();
        }

        @Bean
        StringRedisTemplate stringRedisTemplate(IsolatedRedis verificationRedis) {
            return verificationRedis.template();
        }
    }

    @Autowired private Clock businessClock;
    @Autowired private IsolatedRedis verificationRedis;
    @Autowired private StringRedisTemplate redis;
    @Autowired private IShopVerificationService verificationService;
    @Autowired private ShopMapper shopMapper;
    @Autowired private ShopBusinessStatusMapper statusMapper;
    @Autowired private GroupOfferMapper offerMapper;
    @Autowired private CouponActivityMapper activityMapper;
    @Autowired private VoucherMapper voucherMapper;
    @Autowired private SeckillVoucherMapper seckillMapper;
    @Autowired private JdbcTemplate jdbc;

    private LocalDateTime now;
    private Long shopId;

    @BeforeEach
    void setUp() {
        verificationRedis.clear();
        now = LocalDateTime.now(businessClock);
        shopId = createShop("10:00-22:00");
    }

    @Test
    void temporaryClosureTakesPrecedenceAndOnlyAppliesDuringItsEffectiveWindow() {
        ShopSnapshot published = verify("2026-12-03T13:00:00Z", shopId).get(0);
        assertEquals(ShopSnapshot.OpeningStatus.OPEN, published.getOpeningStatus());
        assertEquals(ShopSnapshot.OpeningSource.PUBLISHED_HOURS, published.getOpeningSource());
        assertEquals(OffsetDateTime.parse("2026-12-03T18:00:00+08:00"), published.getCheckedAt());

        long closureId = recordStatus(ShopBusinessStatus.Status.TEMPORARILY_CLOSED, now.plusHours(2),
                now.plusHours(3), now.minusMinutes(15));
        long confirmedOpen = recordStatus(ShopBusinessStatus.Status.OPEN, now.plusHours(2),
                now.plusHours(5), now.minusMinutes(5));
        recordStatus(ShopBusinessStatus.Status.TEMPORARILY_CLOSED, now.plusHours(3),
                now.plusHours(6), now.plusMinutes(5));

        ShopSnapshot closed = verify("2026-12-03T20:00:00+08:00", shopId).get(0);
        assertEquals(ShopSnapshot.OpeningStatus.TEMPORARILY_CLOSED, closed.getOpeningStatus());
        assertEquals(ShopSnapshot.OpeningSource.MERCHANT_CONFIRMED, closed.getOpeningSource());
        assertEquals(closureId, closed.getMerchantEvidence().getRecordId());
        assertEquals(OffsetDateTime.parse("2026-12-03T21:00:00+08:00"), closed.getMerchantEvidence().getEndsAt());

        ShopSnapshot after = verify("2026-12-03T21:00:00+08:00", shopId).get(0);
        assertEquals(ShopSnapshot.OpeningStatus.OPEN, after.getOpeningStatus());
        assertEquals(confirmedOpen, after.getMerchantEvidence().getRecordId());
        assertEquals(ShopSnapshot.OpeningStatus.CLOSED, verify("2026-12-03T23:00:00+08:00", shopId).get(0).getOpeningStatus());
    }

    @Test
    void batchDistinguishesUnknownHoursMissingShopAndKeepsRequestOrder() {
        Long unknown = createShop("待核实");
        Long missing = Long.MAX_VALUE;
        List<ShopSnapshot> result = verify("2026-12-03T20:00:00+08:00", unknown, shopId, unknown, missing);
        assertEquals(Arrays.asList(unknown, shopId, missing),
                result.stream().map(ShopSnapshot::getShopId).collect(Collectors.toList()));
        assertEquals(ShopSnapshot.OpeningStatus.UNKNOWN, result.get(0).getOpeningStatus());
        assertEquals(ShopSnapshot.OpeningSource.UNKNOWN, result.get(0).getOpeningSource());
        assertEquals(ShopSnapshot.OpeningStatus.NOT_FOUND, result.get(2).getOpeningStatus());
        assertTrue(result.get(2).getOffers().isEmpty());
    }

    @Test
    void verifiesOffersFreeCouponsAndActualSeckillStockInOneSnapshot() {
        long first = createOffer(1);
        long second = createOffer(1);
        long withdrawn = createOffer(0);
        long free = createActivity(null, 2, now.minusHours(1), now.plusHours(2), first, second);
        long soldOut = createActivity(null, 0, now.minusHours(1), now.plusHours(2), first);
        long expired = createActivity(null, 4, now.minusHours(2), now.minusHours(1), first);
        long future = createActivity(null, 4, now.plusHours(1), now.plusHours(2), first);
        long noActiveOffer = createActivity(null, 2, now.minusHours(1), now.plusHours(2), withdrawn);

        long paid = createVoucher(1, 3, now.minusHours(1), now.plusHours(1));
        long paidActivity = createActivity(paid, 0, now.minusHours(1), now.plusHours(1), first, second);
        long reserved = createVoucher(1, 2, now.minusHours(1), now.plusHours(1));
        long missingStock = createVoucher(1, 2, now.minusHours(1), now.plusHours(1));
        long endsNow = createVoucher(1, 2, now.minusHours(1), now);
        long legacy = createVoucher(0, 0, null, null);
        redis.opsForValue().set(RedisConstants.SECKILL_STOCK_KEY + paid, "1");
        redis.opsForValue().set(RedisConstants.SECKILL_STOCK_KEY + reserved, "0");

        ShopSnapshot snapshot = verify("2026-12-03T21:00:00+08:00", shopId).get(0);
        assertEquals(Arrays.asList(ShopSnapshot.OfferStatus.ON_SALE, ShopSnapshot.OfferStatus.ON_SALE,
                        ShopSnapshot.OfferStatus.OFF_SHELF),
                snapshot.getOffers().stream().map(ShopSnapshot.OfferSnapshot::getStatus).collect(Collectors.toList()));
        CouponSnapshot freeCoupon = findActivity(snapshot, free);
        assertEquals(CouponStatus.AVAILABLE, freeCoupon.getStatus());
        assertEquals(Arrays.asList(first, second), freeCoupon.getOfferIds());
        assertEquals(CouponStatus.SOLD_OUT, findActivity(snapshot, soldOut).getStatus());
        assertEquals(CouponStatus.EXPIRED, findActivity(snapshot, expired).getStatus());
        assertEquals(CouponStatus.NOT_STARTED, findActivity(snapshot, future).getStatus());
        assertEquals(CouponStatus.NO_ACTIVE_OFFER, findActivity(snapshot, noActiveOffer).getStatus());

        CouponSnapshot paidCoupon = findVoucher(snapshot, paid);
        assertEquals(paidActivity, paidCoupon.getCouponActivityId());
        assertEquals(Arrays.asList(first, second), paidCoupon.getOfferIds());
        assertEquals(CouponStatus.AVAILABLE, paidCoupon.getStatus());
        assertEquals(1L, paidCoupon.getStock());
        assertEquals(1, snapshot.getCoupons().stream().filter(coupon -> Long.valueOf(paid).equals(coupon.getVoucherId())).count());
        assertEquals(CouponStatus.SOLD_OUT, findVoucher(snapshot, reserved).getStatus());
        assertEquals(CouponStatus.UNKNOWN, findVoucher(snapshot, missingStock).getStatus());
        assertNull(findVoucher(snapshot, missingStock).getStock());
        assertEquals(CouponStatus.EXPIRED, findVoucher(snapshot, endsNow).getStatus());
        assertEquals(CouponStatus.LISTED, findVoucher(snapshot, legacy).getStatus());
        assertNull(findVoucher(snapshot, legacy).getStock());

        assertEquals(1, offerMapper.updateById(new GroupOffer().setId(first).setStatus(0)));
        assertEquals(1, offerMapper.updateById(new GroupOffer().setId(second).setStatus(0)));
        ShopSnapshot rechecked = verify("2026-12-03T21:00:00+08:00", shopId).get(0);
        assertEquals(ShopSnapshot.OfferStatus.OFF_SHELF, rechecked.getOffers().get(0).getStatus());
        assertEquals(CouponStatus.NO_ACTIVE_OFFER, findActivity(rechecked, free).getStatus());
        assertEquals(CouponStatus.NO_ACTIVE_OFFER, findVoucher(rechecked, paid).getStatus());
    }

    @Test
    void endpointRequiresLoginAndReturnsVerificationEvidence() throws Exception {
        long recordId = recordStatus(ShopBusinessStatus.Status.TEMPORARILY_CLOSED, now.plusHours(2),
                now.plusHours(4), now);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AssistantShopController(mock(IShopService.class), verificationService))
                .addInterceptors(new RefreshTokenInterceptor(redis), new LoginInterceptor()).build();
        String path = "/internal/assistant/shops/verify";
        String body = "{\"shopIds\":[" + shopId + "],\"arrivalTime\":\"2026-12-03T21:00:00+08:00\"}";
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());

        String token = "shop-verification-test";
        redis.opsForHash().put(RedisConstants.LOGIN_USER_KEY + token, "id", "1");
        mvc.perform(post(path).header("authorization", token).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].openingStatus").value("TEMPORARILY_CLOSED"))
                .andExpect(jsonPath("$.data[0].openingSource").value("MERCHANT_CONFIRMED"))
                .andExpect(jsonPath("$.data[0].merchantEvidence.recordId").value(recordId))
                .andExpect(jsonPath("$.data[0].checkedAt").exists());
    }

    @SuppressWarnings("unchecked")
    private List<ShopSnapshot> verify(String arrival, Long... shopIds) {
        ShopVerifyRequest request = new ShopVerifyRequest();
        request.setShopIds(Arrays.asList(shopIds));
        request.setArrivalTime(OffsetDateTime.parse(arrival));
        Result result = verificationService.verifyShops(request);
        assertTrue(result.getSuccess(), result.getErrorMsg());
        return (List<ShopSnapshot>) result.getData();
    }

    private CouponSnapshot findActivity(ShopSnapshot snapshot, long id) {
        return snapshot.getCoupons().stream().filter(coupon -> Long.valueOf(id).equals(coupon.getCouponActivityId()))
                .findFirst().orElseThrow(AssertionError::new);
    }

    private CouponSnapshot findVoucher(ShopSnapshot snapshot, long id) {
        return snapshot.getCoupons().stream().filter(coupon -> Long.valueOf(id).equals(coupon.getVoucherId()))
                .findFirst().orElseThrow(AssertionError::new);
    }

    private long createShop(String openHours) {
        Shop shop = new Shop().setName("批量核验验收商家").setTypeId(1L).setImages("").setAddress("验收地址")
                .setX(120D).setY(30D).setSold(0).setComments(0).setScore(0).setOpenHours(openHours);
        assertEquals(1, shopMapper.insert(shop));
        return shop.getId();
    }

    private long recordStatus(ShopBusinessStatus.Status status, LocalDateTime startsAt, LocalDateTime endsAt,
                              LocalDateTime confirmedAt) {
        ShopBusinessStatus record = new ShopBusinessStatus();
        record.setShopId(shopId);
        record.setStatus(status);
        record.setStartsAt(startsAt);
        record.setEndsAt(endsAt);
        record.setConfirmedAt(confirmedAt);
        record.setReason("门店确认");
        assertEquals(1, statusMapper.insert(record));
        return record.getId();
    }

    private long createOffer(int status) {
        GroupOffer offer = new GroupOffer().setShopId(shopId).setTitle("验收套餐").setPriceCents(28000L)
                .setServesPeople(3).setStatus(status).setPriceVersion(1);
        assertEquals(1, offerMapper.insert(offer));
        return offer.getId();
    }

    private long createActivity(Long voucherId, int stock, LocalDateTime startsAt, LocalDateTime endsAt, long... offerIds) {
        CouponActivity activity = new CouponActivity();
        activity.setSeckillVoucherId(voucherId);
        activity.setTitle("验收券活动");
        activity.setDiscountStage(voucherId == null ? "MERCHANT_FIXED" : "VOUCHER_FIXED");
        activity.setMinSpendCents(0L);
        activity.setDiscountCents(6000L);
        activity.setStock(stock);
        activity.setStartsAt(startsAt);
        activity.setEndsAt(endsAt);
        activity.setStatus(1);
        activity.setRuleVersion(1);
        assertEquals(1, activityMapper.insert(activity));
        for (long offerId : offerIds) {
            jdbc.update("INSERT INTO tb_coupon_scope (coupon_activity_id, offer_id) VALUES (?, ?)", activity.getId(), offerId);
        }
        return activity.getId();
    }

    private long createVoucher(int type, int stock, LocalDateTime begin, LocalDateTime end) {
        Voucher voucher = new Voucher().setShopId(shopId).setTitle("验收代金券").setType(type).setStatus(1)
                .setPayValue(4500L).setActualValue(6000L);
        assertEquals(1, voucherMapper.insert(voucher));
        if (type == 1) {
            assertEquals(1, seckillMapper.insert(new SeckillVoucher().setVoucherId(voucher.getId())
                    .setStock(stock).setBeginTime(begin).setEndTime(end)));
        }
        return voucher.getId();
    }
}
