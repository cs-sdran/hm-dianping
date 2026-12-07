package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.config.TimeConfig;
import com.hmdp.controller.AssistantShopController;
import com.hmdp.dto.Result;
import com.hmdp.dto.ShopCandidateCard;
import com.hmdp.dto.ShopSearchRequest;
import com.hmdp.entity.GroupOffer;
import com.hmdp.entity.Shop;
import com.hmdp.interceptor.LoginInterceptor;
import com.hmdp.interceptor.RefreshTokenInterceptor;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IGroupOfferService;
import com.hmdp.service.IShopVerificationService;
import com.hmdp.support.IsolatedRedis;
import com.hmdp.utils.RedisConstants;
import org.junit.jupiter.api.*;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** GEO 使用真实 Redis；店铺 Mapper 使用模拟对象。 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ShopGeoServiceTest {
    private IsolatedRedis instance;
    private StringRedisTemplate redis;
    private ShopServiceImpl shops;
    private ShopMapper mapper;
    private IGroupOfferService groupOfferService;

    @BeforeAll
    void start() throws Exception {
        instance = new IsolatedRedis();
        redis = instance.template();
    }

    @AfterAll
    void stop() throws Exception {
        if (instance != null) {
            instance.close();
        }
    }

    @BeforeEach
    void setUp() {
        instance.clear();
        shops = new ShopServiceImpl();
        mapper = mock(ShopMapper.class);
        groupOfferService = mock(IGroupOfferService.class);
        ReflectionTestUtils.setField(shops, "stringRedisTemplate", redis);
        ReflectionTestUtils.setField(shops, "baseMapper", mapper);
        ReflectionTestUtils.setField(shops, "businessClock", new TimeConfig().businessClock());
        ReflectionTestUtils.setField(shops, "groupOfferService", groupOfferService);
    }

    @SuppressWarnings("unchecked")
    private List<Shop> shopList(Result result) {
        assertTrue(result.getSuccess(), result.getErrorMsg());
        return (List<Shop>) result.getData();
    }

    private Shop shop(long id, long type, double longitude) {
        return new Shop().setId(id).setTypeId(type).setName("shop-" + id).setX(longitude).setY(30D);
    }

    private GroupOffer offer(long id, long shopId, long priceCents, int servesPeople) {
        return new GroupOffer().setId(id).setShopId(shopId).setTitle("套餐-" + id)
                .setPriceCents(priceCents).setServesPeople(servesPeople).setStatus(1);
    }

    @SuppressWarnings("unchecked")
    private List<ShopCandidateCard> shopCards(Result result) {
        assertTrue(result.getSuccess(), result.getErrorMsg());
        return (List<ShopCandidateCard>) result.getData();
    }

    private void database(List<Shop> records) {
        when(mapper.selectList(any())).thenReturn(records);
        when(mapper.selectBatchIds(anyCollection())).thenAnswer(invocation -> {
            Collection<?> ids = invocation.getArgument(0);
            List<Shop> found = records.stream().filter(shop -> ids.contains(shop.getId()))
                    .collect(Collectors.toList());
            Collections.reverse(found); // 数据库返回顺序故意不同，验证服务恢复距离顺序。
            return found;
        });
    }

    @Test
    void geoAutoImportsFiltersFiveKilometersAndPaginatesInDistanceOrder() {
        List<Shop> records = Arrays.asList(shop(90, 1, 120), shop(10, 1, 120.001), shop(80, 1, 120.002),
                shop(20, 1, 120.003), shop(70, 1, 120.004), shop(30, 1, 120.005), shop(60, 1, 120.006),
                shop(99, 1, 121));
        database(records);
        List<Shop> first = shopList(shops.queryShopByType(1, 1, 120D, 30D));
        List<Shop> second = shopList(shops.queryShopByType(1, 2, 120D, 30D));
        assertEquals(Arrays.asList(90L, 10L, 80L, 20L, 70L), first.stream().map(Shop::getId).collect(Collectors.toList()));
        assertEquals(Arrays.asList(30L, 60L), second.stream().map(Shop::getId).collect(Collectors.toList()));
        assertTrue(shopList(shops.queryShopByType(1, 3, 120D, 30D)).isEmpty());
        assertTrue(first.get(0).getDistance() < 1);
        for (int i = 1; i < first.size(); i++) {
            assertTrue(first.get(i).getDistance() > first.get(i - 1).getDistance());
        }
        verify(mapper, times(1)).selectList(any());
    }

    @Test
    void geoTypeIsolationAndEmptyIndexReturnEmptyLists() {
        redis.opsForGeo().add("shop:geo:2", new Point(120, 30), "2");
        when(mapper.selectList(any())).thenReturn(Collections.emptyList());
        assertTrue(shopList(shops.queryShopByType(1, 1, 120D, 30D)).isEmpty());
        verify(mapper, never()).selectBatchIds(anyCollection());
    }

    @Test
    void invalidGeoArgumentsFailBeforeReadingDatabase() {
        assertFalse(shops.queryShopByType(1, 0, 120D, 30D).getSuccess());
        assertFalse(shops.queryShopByType(0, 1, 120D, 30D).getSuccess());
        assertFalse(shops.queryShopByType(1, 1, 120D, null).getSuccess());
        assertFalse(shops.queryShopByType(1, 1, 181D, 30D).getSuccess());
        assertFalse(shops.queryShopByType(1, 1, 120D, 86D).getSuccess());
        assertFalse(shops.queryShopByType(1, 1, Double.NaN, 30D).getSuccess());
        verifyNoInteractions(mapper);
        assertTrue(redis.keys("*").isEmpty());
    }

    @Test
    void assistantSearchRejectsInvalidArgumentsBeforeReadingRedisOrDatabase() {
        assertEquals("搜索请求不能为空", shops.searchNearbyShops(null).getErrorMsg());
        ShopSearchRequest request = new ShopSearchRequest();
        assertEquals("商铺类型和页码必须大于0", shops.searchNearbyShops(request).getErrorMsg());
        request.setTypeId(1);
        request.setCurrent(0);
        assertEquals("商铺类型和页码必须大于0", shops.searchNearbyShops(request).getErrorMsg());
        request.setCurrent(1);

        request.setY(30D);
        assertEquals("请提供有效的经度和纬度", shops.searchNearbyShops(request).getErrorMsg());
        request.setX(120D);
        assertEquals("搜索半径必须大于 0 米", shops.searchNearbyShops(request).getErrorMsg());
        request.setRadiusMeters(0);
        assertEquals("搜索半径必须大于 0 米", shops.searchNearbyShops(request).getErrorMsg());
        request.setRadiusMeters(2000);
        assertEquals("请提供预计到店时间", shops.searchNearbyShops(request).getErrorMsg());
        request.setArrivalTime(OffsetDateTime.parse("2026-12-03T23:00:00+08:00"));
        request.setPeople(0);
        assertEquals("用餐人数必须大于 0", shops.searchNearbyShops(request).getErrorMsg());
        request.setPeople(3);
        request.setBudgetPerPersonCents(-1L);
        assertEquals("人均预算不能为负数", shops.searchNearbyShops(request).getErrorMsg());

        verifyNoInteractions(mapper);
        verifyNoInteractions(groupOfferService);
        assertTrue(redis.keys("*").isEmpty());
    }

    @Test
    void assistantSearchUsesTheRequestedRadiusAndReturnsShopsInDistanceOrder() {
        Shop nearer = shop(70, 1, 120.010).setOpenHours("00:00-24:00");
        Shop farther = shop(10, 1, 120.030).setOpenHours("00:00-24:00");
        database(Arrays.asList(nearer, farther));

        ShopSearchRequest request = new ShopSearchRequest();
        request.setTypeId(1);
        request.setX(120D);
        request.setY(30D);
        request.setArrivalTime(OffsetDateTime.parse("2026-12-03T23:00:00+08:00"));
        request.setRadiusMeters(2000);
        List<Shop> withinTwoKilometers = shopList(shops.searchNearbyShops(request));
        assertEquals(1, withinTwoKilometers.size());
        assertEquals(70L, withinTwoKilometers.get(0).getId());
        assertTrue(withinTwoKilometers.get(0).getDistance() < 2000);

        request.setRadiusMeters(5000);
        List<Shop> withinFiveKilometers = shopList(shops.searchNearbyShops(request));
        assertEquals(Arrays.asList(70L, 10L), withinFiveKilometers.stream().map(Shop::getId).collect(Collectors.toList()));
        assertTrue(withinFiveKilometers.get(1).getDistance() > 2000);
        assertTrue(withinFiveKilometers.get(1).getDistance() < 5000);
        verifyNoInteractions(groupOfferService);
    }

    @Test
    void assistantSearchRanksAffordablePackageBeforePagingAndReturnsOneCardPerShop() {
        List<Shop> records = new ArrayList<>();
        for (int id = 1; id <= 5; id++) {
            records.add(shop(id, 1, 120D + id * 0.001).setOpenHours("00:00-24:00").setAvgPrice(110L));
        }
        records.add(shop(6, 1, 120.006).setOpenHours("00:00-24:00").setAvgPrice(120L));
        records.add(shop(7, 1, 120.007).setOpenHours("00:00-24:00").setAvgPrice(80L));
        records.add(shop(8, 1, 120.008).setOpenHours("10:00-22:00").setAvgPrice(50L));
        records.add(shop(9, 1, 120.030).setOpenHours("00:00-24:00").setAvgPrice(60L));
        database(records);

        when(groupOfferService.list(any())).thenAnswer(invocation -> {
            QueryWrapper<GroupOffer> query = invocation.getArgument(0);
            String sql = query.getSqlSegment();
            assertTrue(sql.contains("shop_id IN"));
            assertTrue(sql.contains("status ="));
            assertTrue(sql.contains("serves_people >"));
            Collection<Object> values = query.getParamNameValuePairs().values();
            assertTrue(values.containsAll(Arrays.asList(1L, 2L, 3L, 4L, 5L, 6L, 7L, 1, 0)));
            assertFalse(values.contains(8L));
            assertFalse(values.contains(9L));
            return Arrays.asList(offer(60, 6, 15500, 2), offer(62, 6, 27000, 3), offer(61, 6, 27000, 4));
        });

        ShopSearchRequest request = dinnerSearch(3, 10000L);
        Result firstPage = shops.searchNearbyShops(request);
        List<ShopCandidateCard> cards = shopCards(firstPage);
        assertEquals(7L, firstPage.getTotal());
        assertEquals(Arrays.asList(6L, 7L, 1L, 2L, 3L),
                cards.stream().map(card -> card.getShop().getId()).collect(Collectors.toList()));
        ShopCandidateCard supplemented = cards.get(0);
        assertEquals(12000L, supplemented.getRegisteredAvgPriceCents());
        assertEquals(15500L, supplemented.getLowestOfferPriceCents());
        assertEquals(61L, supplemented.getOfferEstimate().getOfferId());
        assertEquals(1, supplemented.getOfferEstimate().getQuantity());
        assertEquals(27000L, supplemented.getOfferEstimate().getTotalPriceCents());
        assertEquals(9000L, supplemented.getOfferEstimate().getPerPersonCents());
        assertEquals(ShopCandidateCard.BudgetSource.GROUP_OFFER, supplemented.getBudgetSource());
        assertEquals(Boolean.TRUE, supplemented.getWithinBudget());
        assertEquals(ShopCandidateCard.BudgetSource.REGISTERED_AVG_PRICE, cards.get(1).getBudgetSource());
        assertEquals(Boolean.FALSE, cards.get(2).getWithinBudget());

        request.setCurrent(2);
        assertEquals(Arrays.asList(4L, 5L), shopCards(shops.searchNearbyShops(request)).stream()
                .map(card -> card.getShop().getId()).collect(Collectors.toList()));
        verify(groupOfferService, times(2)).list(any());
    }

    @Test
    void assistantSearchFiltersCuisineBeforePaginationAndUsesMatchingOffersForBudget() {
        List<Shop> records = new ArrayList<>();
        for (int id = 1; id <= 6; id++) {
            records.add(shop(id, 1, 120D + id * 0.001).setName("小面馆" + id).setOpenHours("00:00-24:00"));
        }
        records.add(shop(7, 1, 120.007).setName("老北京铜锅涮羊肉").setOpenHours("00:00-24:00").setAvgPrice(40L));
        records.add(shop(8, 1, 120.008).setName("北岸牛肉火锅").setOpenHours("00:00-24:00"));
        records.add(shop(9, 1, 120.009).setName("运河餐厅").setOpenHours("00:00-24:00"));
        database(records);
        when(groupOfferService.list(any())).thenReturn(Arrays.asList(
                offer(71, 7, 4000, 2).setTitle("双人烤肉套餐"),
                offer(72, 7, 18000, 2).setTitle("双人铜锅套餐"),
                offer(81, 8, 14000, 2).setTitle("牛肉火锅套餐"),
                offer(91, 9, 15000, 2).setTitle("酸菜火锅套餐")));

        ShopSearchRequest request = dinnerSearch(2, 8000L);
        request.setFoodKeyword("火锅");
        Result result = shops.searchNearbyShops(request);
        List<ShopCandidateCard> cards = shopCards(result);

        assertEquals(3L, result.getTotal());
        assertEquals(Arrays.asList(8L, 9L, 7L), cards.stream().map(card -> card.getShop().getId()).collect(Collectors.toList()));
        assertEquals("双人铜锅套餐", cards.get(2).getOfferEstimate().getOfferTitle());
        assertEquals(9000L, cards.get(2).getOfferEstimate().getPerPersonCents());
        assertEquals(Boolean.FALSE, cards.get(2).getWithinBudget());
    }

    @Test
    void assistantSearchRoundsUpPurchaseQuantityAndComparesBudgetAtCentPrecision() {
        database(Collections.singletonList(shop(6, 1, 120.006).setOpenHours("00:00-24:00")));
        when(groupOfferService.list(any())).thenReturn(Arrays.asList(offer(60, 6, Long.MAX_VALUE, 1),
                offer(61, 6, 10000, 2)));
        ShopSearchRequest request = dinnerSearch(3, 6666L);

        ShopCandidateCard card = shopCards(shops.searchNearbyShops(request)).get(0);
        assertEquals(2, card.getOfferEstimate().getQuantity());
        assertEquals(20000L, card.getOfferEstimate().getTotalPriceCents());
        assertEquals(6667L, card.getOfferEstimate().getPerPersonCents());
        assertEquals(Boolean.FALSE, card.getWithinBudget());
        request.setBudgetPerPersonCents(6667L);
        assertEquals(Boolean.TRUE, shopCards(shops.searchNearbyShops(request)).get(0).getWithinBudget());

        request.setBudgetPerPersonCents(null);
        assertNull(shopCards(shops.searchNearbyShops(request)).get(0).getWithinBudget());
        request.setPeople(null);
        request.setBudgetPerPersonCents(10000L);
        ShopCandidateCard noGroupSize = shopCards(shops.searchNearbyShops(request)).get(0);
        assertNull(noGroupSize.getOfferEstimate());
        assertNull(noGroupSize.getWithinBudget());
        assertEquals(10000L, noGroupSize.getLowestOfferPriceCents());
    }

    private ShopSearchRequest dinnerSearch(Integer people, Long budgetPerPerson) {
        ShopSearchRequest request = new ShopSearchRequest();
        request.setTypeId(1);
        request.setX(120D);
        request.setY(30D);
        request.setRadiusMeters(2000);
        request.setArrivalTime(OffsetDateTime.parse("2026-12-03T23:00:00+08:00"));
        request.setPeople(people);
        request.setBudgetPerPersonCents(budgetPerPerson);
        return request;
    }

    @Test
    void assistantSearchFiltersClosedAndUnknownHoursBeforePaginating() {
        List<Shop> records = new ArrayList<>();
        for (int id = 1; id <= 5; id++) {
            records.add(shop(id, 1, 120D + id * 0.001).setOpenHours("10:00-22:00"));
        }
        records.add(shop(6, 1, 120.006).setOpenHours("18:00-02:00"));
        records.add(shop(7, 1, 120.007).setOpenHours("待核实"));
        for (int id = 8; id <= 13; id++) {
            records.add(shop(id, 1, 120D + id * 0.001).setOpenHours("00:00-24:00"));
        }
        database(records);

        ShopSearchRequest request = new ShopSearchRequest();
        request.setTypeId(1);
        request.setX(120D);
        request.setY(30D);
        request.setRadiusMeters(2000);
        request.setArrivalTime(OffsetDateTime.parse("2026-12-03T15:00:00Z")); // 北京时间 23:00

        Result firstPage = shops.searchNearbyShops(request);
        assertEquals(7L, firstPage.getTotal());
        assertEquals(Arrays.asList(6L, 8L, 9L, 10L, 11L),
                shopList(firstPage).stream().map(Shop::getId).collect(Collectors.toList()));

        request.setCurrent(2);
        Result secondPage = shops.searchNearbyShops(request);
        assertEquals(7L, secondPage.getTotal());
        assertEquals(Arrays.asList(12L, 13L),
                shopList(secondPage).stream().map(Shop::getId).collect(Collectors.toList()));

        request.setCurrent(Integer.MAX_VALUE);
        Result outOfRange = shops.searchNearbyShops(request);
        assertEquals(7L, outOfRange.getTotal());
        assertTrue(shopList(outOfRange).isEmpty());
    }

    @Test
    void assistantSearchEndpointAcceptsLoggedInRequestsAndParsesArrivalTime() throws Exception {
        database(Collections.singletonList(shop(32, 1, 120.001).setOpenHours("18:00-02:00").setAvgPrice(120L)));
        when(groupOfferService.list(any())).thenReturn(Collections.singletonList(
                offer(320, 32, 27000, 3).setTitle("三人铜锅套餐")));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new AssistantShopController(shops, mock(IShopVerificationService.class)))
                .addInterceptors(new RefreshTokenInterceptor(redis), new LoginInterceptor())
                .build();
        String path = "/internal/assistant/shops/search";
        String request = "{\"typeId\":1,\"x\":120,\"y\":30,\"radiusMeters\":2000,"
                + "\"arrivalTime\":\"2026-12-03T15:00:00Z\"}";
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isUnauthorized());

        String token = "shop-search-test-token";
        redis.opsForHash().put(RedisConstants.LOGIN_USER_KEY + token, "id", "1");
        mvc.perform(post(path).header("authorization", token).contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.data[0].id").value(32));

        String budgetRequest = request.substring(0, request.length() - 1) + ",\"people\":3,\"budgetPerPersonCents\":10000}";
        mvc.perform(post(path).header("authorization", token).contentType(MediaType.APPLICATION_JSON).content(budgetRequest))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(32))
                .andExpect(jsonPath("$.data[0].avgPrice").value(120))
                .andExpect(jsonPath("$.data[0].registeredAvgPriceCents").value(12000))
                .andExpect(jsonPath("$.data[0].lowestOfferPriceCents").value(27000))
                .andExpect(jsonPath("$.data[0].offerEstimate.offerId").value(320))
                .andExpect(jsonPath("$.data[0].offerEstimate.perPersonCents").value(9000))
                .andExpect(jsonPath("$.data[0].withinBudget").value(true));

        String cuisineRequest = budgetRequest.substring(0, budgetRequest.length() - 1) + ",\"foodKeyword\":\"火锅\"}";
        mvc.perform(post(path).header("authorization", token).contentType(MediaType.APPLICATION_JSON).content(cuisineRequest))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Hmdp-Food-Filter", "applied"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.data[0].offerEstimate.offerTitle").value("三人铜锅套餐"));

        mvc.perform(post(path).header("authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content(request.replace("2026-12-03T15:00:00Z", "2026-12-03T23:00:00")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @SuppressWarnings("unchecked")
    void absentCoordinatesUseOriginalDatabasePagination() {
        when(mapper.selectPage(any(), any())).thenAnswer(invocation -> {
            Page<Shop> page = invocation.getArgument(0);
            QueryWrapper<Shop> query = invocation.getArgument(1);
            assertTrue(query.getSqlSegment().contains("type_id ="));
            assertEquals(2L, page.getCurrent());
            assertEquals(5L, page.getSize());
            page.setRecords(Collections.singletonList(shop(1, 1, 120)));
            return page;
        });
        assertEquals(1, shopList(shops.queryShopByType(1, 2, null, null)).size());
        assertTrue(redis.keys("*").isEmpty());
    }

    @Test
    void newShopInvalidatesWholeTypeIndexSoOlderShopsAreNotLost() {
        Shop older = shop(90, 1, 120);
        Shop added = shop(10, 1, 120.001);
        redis.opsForGeo().add("shop:geo:1", new Point(120, 30), "90");
        when(mapper.insert(added)).thenReturn(1);
        assertTrue(shops.saveShop(added).getSuccess());
        assertFalse(redis.hasKey("shop:geo:1"));
        database(Arrays.asList(older, added));
        assertEquals(2, shopList(shops.queryShopByType(1, 1, 120D, 30D)).size());
    }

    @Test
    void shopUpdateInvalidatesOldAndNewTypesAndExistingDetailCaches() {
        Shop old = shop(90, 1, 120);
        Shop changed = shop(90, 2, 120.001);
        redis.opsForGeo().add("shop:geo:1", new Point(120, 30), "90");
        redis.opsForGeo().add("shop:geo:2", new Point(120, 30), "10");
        redis.opsForValue().set("cache:shop:90", "old");
        redis.opsForValue().set("cache:shop:logic90", "old");
        when(mapper.selectById(90L)).thenReturn(old);
        when(mapper.updateById(changed)).thenReturn(1);
        assertTrue(shops.updateShop(changed).getSuccess());
        assertFalse(redis.hasKey("shop:geo:1"));
        assertFalse(redis.hasKey("shop:geo:2"));
        assertFalse(redis.hasKey("cache:shop:90"));
        assertFalse(redis.hasKey("cache:shop:logic90"));
    }

    @Test
    void unsuccessfulShopWriteDoesNotInvalidateExistingGeoData() {
        Shop original = shop(90, 1, 120);
        redis.opsForGeo().add("shop:geo:1", new Point(120, 30), "90");
        when(mapper.insert(any())).thenReturn(0);
        assertFalse(shops.saveShop(original).getSuccess());
        assertTrue(redis.hasKey("shop:geo:1"));
        when(mapper.selectById(90L)).thenReturn(original);
        when(mapper.updateById(any())).thenReturn(0);
        assertFalse(shops.updateShop(new Shop().setId(90L).setName("new name")).getSuccess());
        assertTrue(redis.hasKey("shop:geo:1"));
    }
}
