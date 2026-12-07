package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.dto.ShopCandidateCard;
import com.hmdp.dto.ShopSearchRequest;
import com.hmdp.entity.GroupOffer;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IGroupOfferService;
import com.hmdp.service.IShopService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.CacheClient;
import com.hmdp.utils.ShopOpeningHours;
import com.hmdp.utils.SystemConstants;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Resource;
import java.time.Clock;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    private static final Logger log = LoggerFactory.getLogger(ShopServiceImpl.class);

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private CacheClient cacheClient;

    @Resource
    private Clock businessClock;

    @Resource
    private IGroupOfferService groupOfferService;

    @Override
    public Result queryShopByType(Integer typeId, Integer current, Double x, Double y) {
        if (typeId == null || typeId <= 0 || current == null || current <= 0) {
            return Result.fail("商铺类型和页码必须大于0");
        }
        if (x == null && y == null) {
            Page<Shop> page = page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE),
                    new QueryWrapper<Shop>().eq("type_id", typeId).orderByAsc("id"));
            return Result.ok(page.getRecords());
        }
        if (!validCoordinates(x, y)) {
            return Result.fail("请提供有效的经度和纬度");
        }

        long from = (current.longValue() - 1) * SystemConstants.DEFAULT_PAGE_SIZE;
        long end = from + SystemConstants.DEFAULT_PAGE_SIZE;
        GeoResults<RedisGeoCommands.GeoLocation<String>> nearby = findNearby(typeId, x, y, 5000,
                RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                        .includeDistance().sortAscending().limit(end));
        if (nearby == null || nearby.getContent().size() <= from) {
            return Result.ok(Collections.emptyList());
        }
        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> content = nearby.getContent();
        return Result.ok(loadNearbyShops(typeId, content.subList((int) from, content.size())));
    }

    private GeoResults<RedisGeoCommands.GeoLocation<String>> findNearby(Integer typeId, double x, double y,
            int radiusMeters, RedisGeoCommands.GeoRadiusCommandArgs args) {
        ensureGeoIndex(typeId.longValue());
        String key = RedisConstants.SHOP_GEO_KEY + typeId;
        Circle searchArea = new Circle(new Point(x, y), new Distance(radiusMeters, RedisGeoCommands.DistanceUnit.METERS));
        // GEORADIUS 兼容项目使用的 Redis 3.2，返回距离的单位为米。
        return stringRedisTemplate.opsForGeo().radius(key, searchArea, args);
    }

    private List<Shop> loadNearbyShops(Integer typeId, List<GeoResult<RedisGeoCommands.GeoLocation<String>>> locations) {
        List<Long> ids = new ArrayList<>();
        Map<Long, Double> distances = new LinkedHashMap<>();
        for (GeoResult<RedisGeoCommands.GeoLocation<String>> item : locations) {
            Long id = Long.valueOf(item.getContent().getName());
            ids.add(id);
            distances.put(id, item.getDistance().getValue());
        }
        Map<Long, Shop> shopsById = new HashMap<>();
        for (Shop shop : baseMapper.selectBatchIds(ids)) {
            shopsById.put(shop.getId(), shop);
        }
        List<Shop> shops = new ArrayList<>();
        for (Long id : ids) {
            Shop shop = shopsById.get(id);
            if (shop != null && Long.valueOf(typeId).equals(shop.getTypeId())) {
                shop.setDistance(distances.get(id));
                shops.add(shop);
            }
        }
        return shops;
    }

    @Override
    public Result searchNearbyShops(ShopSearchRequest request) {
        if (request == null) {
            return Result.fail("搜索请求不能为空");
        }

        Integer typeId = request.getTypeId();
        Integer current = request.getCurrent();
        if (typeId == null || typeId <= 0 || current == null || current <= 0) {
            return Result.fail("商铺类型和页码必须大于0");
        }
        if (!validCoordinates(request.getX(), request.getY())) {
            return Result.fail("请提供有效的经度和纬度");
        }
        Integer radiusMeters = request.getRadiusMeters();
        if (radiusMeters == null || radiusMeters <= 0) {
            return Result.fail("搜索半径必须大于 0 米");
        }
        if (request.getArrivalTime() == null) {
            return Result.fail("请提供预计到店时间");
        }
        Integer people = request.getPeople();
        if (people != null && people <= 0) {
            return Result.fail("用餐人数必须大于 0");
        }
        Long budgetPerPersonCents = request.getBudgetPerPersonCents();
        if (budgetPerPersonCents != null && budgetPerPersonCents < 0) {
            return Result.fail("人均预算不能为负数");
        }
        String foodKeyword = normalizeFoodText(request.getFoodKeyword());
        if (foodKeyword.length() > 32) {
            return Result.fail("菜品关键词最多 32 个字符");
        }

        // 地理位置和到店营业是硬条件，预算排序在它们筛选完毕后执行。
        GeoResults<RedisGeoCommands.GeoLocation<String>> nearby = findNearby(typeId, request.getX(), request.getY(),
                radiusMeters, RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs().includeDistance().sortAscending());
        if (nearby == null || nearby.getContent().isEmpty()) {
            return Result.ok(Collections.emptyList(), 0L);
        }

        LocalTime localArrivalTime = request.getArrivalTime().atZoneSameInstant(businessClock.getZone()).toLocalTime();
        List<Shop> openShops = loadNearbyShops(typeId, nearby.getContent()).stream()
                .filter(shop -> ShopOpeningHours.evaluate(shop.getOpenHours(), localArrivalTime)
                        == ShopOpeningHours.Status.OPEN)
                .collect(Collectors.toList());
        if (openShops.isEmpty()) {
            return Result.ok(Collections.emptyList(), 0L);
        }

        boolean hasFoodFilter = !foodKeyword.isEmpty();
        boolean needsCards = people != null || budgetPerPersonCents != null || hasFoodFilter;
        Map<Long, List<GroupOffer>> offersByShop = needsCards ? loadOffers(openShops) : Collections.emptyMap();
        if (hasFoodFilter) {
            List<String> keywords = "火锅".equals(foodKeyword)
                    ? Arrays.asList("火锅", "铜锅", "涮锅", "涮羊肉", "羊蝎子")
                    : Collections.singletonList(foodKeyword);
            offersByShop.replaceAll((id, offers) -> offers.stream()
                    .filter(offer -> containsFood(offer.getTitle(), keywords))
                    .collect(Collectors.toList()));
            openShops.removeIf(shop -> !containsFood(shop.getName(), keywords)
                    && offersByShop.getOrDefault(shop.getId(), Collections.emptyList()).isEmpty());
        }

        long from = (current.longValue() - 1) * SystemConstants.DEFAULT_PAGE_SIZE;
        long total = openShops.size();
        if (from >= total) {
            return Result.ok(Collections.emptyList(), total);
        }

        List<?> candidates = needsCards
                ? buildBudgetCards(openShops, people, budgetPerPersonCents, offersByShop, hasFoodFilter)
                : openShops;
        int to = (int) Math.min(from + SystemConstants.DEFAULT_PAGE_SIZE, total);
        return Result.ok(candidates.subList((int) from, to), total);
    }

    private String normalizeFoodText(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private boolean containsFood(String title, List<String> keywords) {
        String normalizedTitle = normalizeFoodText(title);
        return keywords.stream().anyMatch(normalizedTitle::contains);
    }

    private Map<Long, List<GroupOffer>> loadOffers(List<Shop> shops) {
        List<Long> shopIds = shops.stream().map(Shop::getId).collect(Collectors.toList());
        return groupOfferService.list(new QueryWrapper<GroupOffer>()
                        .in("shop_id", shopIds).eq("status", 1).gt("serves_people", 0))
                .stream().collect(Collectors.groupingBy(GroupOffer::getShopId));
    }

    private List<ShopCandidateCard> buildBudgetCards(List<Shop> shops, Integer people, Long budgetPerPersonCents,
            Map<Long, List<GroupOffer>> offersByShop, boolean preferMatchingOffer) {
        List<ShopCandidateCard> cards = new ArrayList<>();
        for (Shop shop : shops) {
            List<GroupOffer> offers = offersByShop.getOrDefault(shop.getId(), Collections.emptyList());
            OptionalLong lowestPrice = offers.stream().mapToLong(GroupOffer::getPriceCents).min();
            Long registeredYuan = shop.getAvgPrice();
            Long registeredCents = registeredYuan != null && registeredYuan >= 0 && registeredYuan <= Long.MAX_VALUE / 100
                    ? registeredYuan * 100
                    : null;
            ShopCandidateCard.OfferEstimate estimate = people == null ? null : bestOfferForGroup(offers, people);

            Long estimatedCents = registeredCents;
            ShopCandidateCard.BudgetSource source = registeredCents == null
                    ? null : ShopCandidateCard.BudgetSource.REGISTERED_AVG_PRICE;
            if (estimate != null && (preferMatchingOffer || registeredCents == null
                    || estimate.getPerPersonCents() <= registeredCents)) {
                estimatedCents = estimate.getPerPersonCents();
                source = ShopCandidateCard.BudgetSource.GROUP_OFFER;
            }
            Boolean withinBudget = budgetPerPersonCents == null || estimatedCents == null
                    ? null : estimatedCents <= budgetPerPersonCents;
            cards.add(new ShopCandidateCard(shop, registeredCents, lowestPrice.isPresent() ? lowestPrice.getAsLong() : null,
                    estimate, source, withinBudget));
        }
        // 同一档保留 GEO 距离顺序。超预算或价格待确认的店仍可供用户比较。
        cards.sort(Comparator.comparing(card -> !Boolean.TRUE.equals(card.getWithinBudget())));
        return cards;
    }

    private ShopCandidateCard.OfferEstimate bestOfferForGroup(List<GroupOffer> offers, int people) {
        ShopCandidateCard.OfferEstimate best = null;
        for (GroupOffer offer : offers) {
            int quantity = (people - 1) / offer.getServesPeople() + 1;
            long unitPrice = offer.getPriceCents();
            if (unitPrice > Long.MAX_VALUE / quantity) {
                continue;
            }
            long totalPrice = unitPrice * quantity;
            if (best != null && (totalPrice > best.getTotalPriceCents()
                    || (totalPrice == best.getTotalPriceCents() && offer.getId() > best.getOfferId()))) {
                continue;
            }
            // 以分计价时人均向上取整，避免把超过预算的套餐判为符合。
            long perPerson = totalPrice / people + (totalPrice % people == 0 ? 0 : 1);
            best = new ShopCandidateCard.OfferEstimate(offer.getId(), offer.getTitle(), unitPrice,
                    offer.getServesPeople(), quantity, totalPrice, perPerson);
        }
        return best;
    }

    private void ensureGeoIndex(Long typeId) {
        String key = RedisConstants.SHOP_GEO_KEY + typeId;
        if (Boolean.TRUE.equals(stringRedisTemplate.hasKey(key))) {
            return;
        }
        // 首次查询或索引失效时，自动导入该类型的全部店铺，无需手动执行初始化测试。
        List<Shop> shops = baseMapper.selectList(new QueryWrapper<Shop>().eq("type_id", typeId));
        Map<String, Point> locations = new LinkedHashMap<>();
        for (Shop shop : shops) {
            if (validCoordinates(shop.getX(), shop.getY())) {
                locations.put(shop.getId().toString(), new Point(shop.getX(), shop.getY()));
            } else {
                log.warn("跳过无效坐标的商户，商户 ID：{}", shop.getId());
            }
        }
        if (!locations.isEmpty()) {
            stringRedisTemplate.opsForGeo().add(key, locations);
        }
    }

    private boolean validCoordinates(Double x, Double y) {
        return x != null && y != null && Double.isFinite(x) && Double.isFinite(y)
                && x >= -180 && x <= 180 && y >= -85.05112878 && y <= 85.05112878;
    }

    @Override
    public Result saveShop(Shop shop) {
        if (shop == null || shop.getTypeId() == null || shop.getTypeId() <= 0
                || !validCoordinates(shop.getX(), shop.getY())) {
            return Result.fail("商铺类型和经纬度不合法");
        }
        if (!save(shop)) {
            return Result.fail("保存商铺失败");
        }
        stringRedisTemplate.delete(RedisConstants.SHOP_GEO_KEY + shop.getTypeId());
        return Result.ok(shop.getId());
    }

    @Override
    public Shop getById(Long id) {
        if (id == null) {
            throw new IllegalArgumentException("商户id不能为空");
        }

        return cacheClient.queryWithLogicalExpire(RedisConstants.CACHE_SHOP_LOGIC_KEY,
                id, Shop.class, RedisConstants.LOCK_SHOP_KEY, baseMapper::selectById,
                RedisConstants.CACHE_SHOP_TTL, TimeUnit.MINUTES);
    }

    @Override
    public Result updateShop(Shop shop) {
        if (shop == null || shop.getId() == null) {
            return Result.fail("商户id不能为空");
        }

        Shop oldShop = baseMapper.selectById(shop.getId());
        if (oldShop == null) {
            return Result.fail("商户不存在");
        }
        Long typeId = shop.getTypeId() == null ? oldShop.getTypeId() : shop.getTypeId();
        Double x = shop.getX() == null ? oldShop.getX() : shop.getX();
        Double y = shop.getY() == null ? oldShop.getY() : shop.getY();
        if (typeId == null || typeId <= 0 || !validCoordinates(x, y)) {
            return Result.fail("商铺类型和经纬度不合法");
        }

        // 首先更新数据库，然后删除缓存
        boolean success = updateById(shop);
        if (!success) {
            return Result.fail("商户不存在");
        }

        stringRedisTemplate.delete(RedisConstants.CACHE_SHOP_KEY + shop.getId());
        stringRedisTemplate.delete(RedisConstants.CACHE_SHOP_LOGIC_KEY + shop.getId());

        // 类型或位置变动后使相关 GEO 索引失效，下次附近查询从数据库完整重建。
        Set<String> geoKeys = new LinkedHashSet<>();
        geoKeys.add(RedisConstants.SHOP_GEO_KEY + oldShop.getTypeId());
        geoKeys.add(RedisConstants.SHOP_GEO_KEY + typeId);
        stringRedisTemplate.delete(geoKeys);

        return Result.ok();
    }



    //获得互斥锁
    @Override
    public boolean trylock(String Key, String token) {
        return cacheClient.tryLock(Key, token);
    }

    @Override
    public void unlock(String Key, String token) {
        cacheClient.unlock(Key, token);
    }



    //设计一个将数据库数据转化为逻辑过期格式，并写入redis的方法
    //传过来的信息：商铺id,逻辑过期时间，逻辑过期单位
    public Result ToLogic(Long shopId, Long logicTime, TimeUnit timeUnit) {
        if (shopId == null || logicTime == null || logicTime <= 0 || timeUnit == null) {
            return Result.fail("商户 ID 和逻辑过期时间不合法");
        }
        String redisKey = RedisConstants.CACHE_SHOP_LOGIC_KEY + shopId;
        Shop shop = baseMapper.selectById(shopId);
        if (shop == null) {
            stringRedisTemplate.opsForValue().set(redisKey, "", RedisConstants.CACHE_NULL_TTL, TimeUnit.MINUTES);
            return Result.fail("未查询到商户");
        }
        cacheClient.setWithLogicalExpire(redisKey, shop, logicTime, timeUnit);
        return Result.ok();
    }




}
