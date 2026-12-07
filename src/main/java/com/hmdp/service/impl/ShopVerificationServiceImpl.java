package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hmdp.dto.Result;
import com.hmdp.dto.ShopCouponActivity;
import com.hmdp.dto.ShopSnapshot;
import com.hmdp.dto.ShopSnapshot.CouponKind;
import com.hmdp.dto.ShopSnapshot.CouponSnapshot;
import com.hmdp.dto.ShopSnapshot.CouponStatus;
import com.hmdp.dto.ShopSnapshot.MerchantEvidence;
import com.hmdp.dto.ShopSnapshot.OfferSnapshot;
import com.hmdp.dto.ShopSnapshot.OfferStatus;
import com.hmdp.dto.ShopSnapshot.OpeningSource;
import com.hmdp.dto.ShopSnapshot.OpeningStatus;
import com.hmdp.dto.ShopVerifyRequest;
import com.hmdp.entity.GroupOffer;
import com.hmdp.entity.Shop;
import com.hmdp.entity.ShopBusinessStatus;
import com.hmdp.entity.Voucher;
import com.hmdp.mapper.CouponActivityMapper;
import com.hmdp.mapper.GroupOfferMapper;
import com.hmdp.mapper.ShopBusinessStatusMapper;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.service.IShopVerificationService;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.ShopOpeningHours;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class ShopVerificationServiceImpl implements IShopVerificationService {
    private final ShopMapper shopMapper;
    private final ShopBusinessStatusMapper businessStatusMapper;
    private final GroupOfferMapper groupOfferMapper;
    private final CouponActivityMapper activityMapper;
    private final VoucherMapper voucherMapper;
    private final StringRedisTemplate redis;
    private final Clock businessClock;

    @Override
    @Transactional(readOnly = true)
    public Result verifyShops(ShopVerifyRequest request) {
        if (request == null || request.getShopIds() == null || request.getShopIds().isEmpty()
                || request.getShopIds().stream().anyMatch(id -> id == null || id <= 0)) {
            return Result.fail("请提供有效的商家 ID");
        }
        if (request.getArrivalTime() == null) {
            return Result.fail("请提供预计到店时间");
        }

        List<Long> shopIds = new ArrayList<>(new LinkedHashSet<>(request.getShopIds()));
        OffsetDateTime checkedAt = OffsetDateTime.now(businessClock).truncatedTo(ChronoUnit.SECONDS);
        OffsetDateTime arrivalTime = request.getArrivalTime().atZoneSameInstant(businessClock.getZone()).toOffsetDateTime();
        LocalDateTime now = checkedAt.toLocalDateTime();
        // 直接批量读取数据库，避开商家详情的逻辑过期缓存。
        Map<Long, Shop> shops = shopMapper.selectBatchIds(shopIds).stream()
                .collect(Collectors.toMap(Shop::getId, Function.identity()));
        Map<Long, ShopBusinessStatus> confirmed = findConfirmedStatuses(shopIds, arrivalTime.toLocalDateTime(), now);
        Map<Long, List<GroupOffer>> offers = groupOfferMapper.selectList(new QueryWrapper<GroupOffer>()
                        .in("shop_id", shopIds).orderByAsc("id"))
                .stream().collect(Collectors.groupingBy(GroupOffer::getShopId));
        Map<Long, List<ShopCouponActivity>> activities = activityMapper.selectForShopVerification(shopIds).stream()
                .collect(Collectors.groupingBy(ShopCouponActivity::getShopId));
        List<Voucher> voucherRecords = voucherMapper.selectForShopVerification(shopIds);
        Map<Long, List<Voucher>> vouchers = voucherRecords.stream().collect(Collectors.groupingBy(Voucher::getShopId));
        Map<Long, Long> redisStocks = readSeckillStocks(voucherRecords);

        List<ShopSnapshot> snapshots = new ArrayList<>();
        for (Long shopId : shopIds) {
            Shop shop = shops.get(shopId);
            if (shop == null) {
                snapshots.add(new ShopSnapshot(shopId, null, null, arrivalTime, checkedAt, OpeningStatus.NOT_FOUND,
                        OpeningSource.UNKNOWN, null, Collections.emptyList(), Collections.emptyList()));
                continue;
            }
            List<OfferSnapshot> shopOffers = offers.getOrDefault(shopId, Collections.emptyList()).stream()
                    .map(offer -> new OfferSnapshot(offer.getId(), offer.getTitle(), offer.getPriceCents(),
                            offer.getServesPeople(), offer.getPriceVersion(),
                            Integer.valueOf(1).equals(offer.getStatus()) ? OfferStatus.ON_SALE : OfferStatus.OFF_SHELF))
                    .collect(Collectors.toList());
            Set<Long> activeOfferIds = shopOffers.stream().filter(offer -> offer.getStatus() == OfferStatus.ON_SALE)
                    .map(OfferSnapshot::getOfferId).collect(Collectors.toSet());
            List<CouponSnapshot> coupons = verifyCoupons(activities.getOrDefault(shopId, Collections.emptyList()),
                    vouchers.getOrDefault(shopId, Collections.emptyList()), activeOfferIds, redisStocks, now);
            snapshots.add(snapshot(shop, confirmed.get(shopId), arrivalTime, checkedAt, shopOffers, coupons));
        }
        return Result.ok(snapshots);
    }

    private Map<Long, ShopBusinessStatus> findConfirmedStatuses(List<Long> shopIds, LocalDateTime arrival, LocalDateTime now) {
        List<ShopBusinessStatus> records = businessStatusMapper.selectList(new QueryWrapper<ShopBusinessStatus>()
                .in("shop_id", shopIds).le("starts_at", arrival).gt("ends_at", arrival)
                .le("confirmed_at", now).orderByDesc("confirmed_at", "id"));
        Map<Long, ShopBusinessStatus> selected = new HashMap<>();
        for (ShopBusinessStatus record : records) {
            // 重叠窗口内优先采用停业记录，其余保留最新确认的记录。
            selected.merge(record.getShopId(), record, (first, next) ->
                    next.getStatus() == ShopBusinessStatus.Status.TEMPORARILY_CLOSED
                            && first.getStatus() != ShopBusinessStatus.Status.TEMPORARILY_CLOSED ? next : first);
        }
        return selected;
    }

    private ShopSnapshot snapshot(Shop shop, ShopBusinessStatus record, OffsetDateTime arrivalTime,
                                  OffsetDateTime checkedAt, List<OfferSnapshot> offers, List<CouponSnapshot> coupons) {
        if (record != null) {
            OpeningStatus status = record.getStatus() == ShopBusinessStatus.Status.TEMPORARILY_CLOSED
                    ? OpeningStatus.TEMPORARILY_CLOSED : OpeningStatus.OPEN;
            MerchantEvidence evidence = new MerchantEvidence(record.getId(), record.getReason(),
                    businessTime(record.getStartsAt()), businessTime(record.getEndsAt()), businessTime(record.getConfirmedAt()));
            return new ShopSnapshot(shop.getId(), shop.getName(), shop.getOpenHours(), arrivalTime, checkedAt,
                    status, OpeningSource.MERCHANT_CONFIRMED, evidence, offers, coupons);
        }

        ShopOpeningHours.Status published = ShopOpeningHours.evaluate(shop.getOpenHours(), arrivalTime.toLocalTime());
        OpeningSource source = published == ShopOpeningHours.Status.UNKNOWN ? OpeningSource.UNKNOWN : OpeningSource.PUBLISHED_HOURS;
        return new ShopSnapshot(shop.getId(), shop.getName(), shop.getOpenHours(), arrivalTime, checkedAt,
                OpeningStatus.valueOf(published.name()), source, null, offers, coupons);
    }

    private List<CouponSnapshot> verifyCoupons(List<ShopCouponActivity> activities, List<Voucher> vouchers,
                                               Set<Long> activeOfferIds, Map<Long, Long> redisStocks, LocalDateTime now) {
        List<CouponSnapshot> coupons = new ArrayList<>();
        Map<Long, List<ShopCouponActivity>> byActivity = activities.stream().collect(Collectors.groupingBy(
                ShopCouponActivity::getId, LinkedHashMap::new, Collectors.toList()));
        Map<Long, List<ShopCouponActivity>> byVoucher = new HashMap<>();
        for (List<ShopCouponActivity> scopes : byActivity.values()) {
            ShopCouponActivity activity = scopes.get(0);
            if (activity.getSeckillVoucherId() != null) {
                byVoucher.put(activity.getSeckillVoucherId(), scopes);
                continue;
            }
            List<Long> offerIds = offerIds(scopes);
            CouponStatus status = activityStatus(activity, now, offerIds, activeOfferIds);
            if (status == CouponStatus.AVAILABLE && activity.getStock() <= 0) {
                status = CouponStatus.SOLD_OUT;
            }
            coupons.add(new CouponSnapshot(activity.getId(), null, activity.getTitle(), CouponKind.FREE_CLAIM,
                    status, activity.getStock().longValue(), businessTime(activity.getStartsAt()),
                    businessTime(activity.getEndsAt()), offerIds));
        }

        for (Voucher voucher : vouchers) {
            List<ShopCouponActivity> scopes = byVoucher.getOrDefault(voucher.getId(), Collections.emptyList());
            coupons.add(verifyVoucher(voucher, scopes, activeOfferIds, redisStocks.get(voucher.getId()), now));
        }
        return coupons;
    }

    private CouponSnapshot verifyVoucher(Voucher voucher, List<ShopCouponActivity> scopes, Set<Long> activeOfferIds,
                                         Long redisStock, LocalDateTime now) {
        boolean seckill = Integer.valueOf(1).equals(voucher.getType());
        CouponKind kind = seckill ? CouponKind.SECKILL : CouponKind.LEGACY;
        Long stock = seckill ? effectiveStock(voucher.getStock(), redisStock) : null;
        List<Long> offerIds = offerIds(scopes);
        ShopCouponActivity activity = scopes.isEmpty() ? null : scopes.get(0);
        CouponStatus status = listedStatus(voucher);
        if (status == CouponStatus.LISTED && seckill) {
            status = seckillStatus(voucher, stock, now);
            if (status == CouponStatus.AVAILABLE && activity != null) {
                status = activityStatus(activity, now, offerIds, activeOfferIds);
            }
        }
        return new CouponSnapshot(activity == null ? null : activity.getId(), voucher.getId(), voucher.getTitle(),
                kind, status, stock, businessTime(voucher.getBeginTime()), businessTime(voucher.getEndTime()), offerIds);
    }

    private CouponStatus listedStatus(Voucher voucher) {
        if (Integer.valueOf(1).equals(voucher.getStatus())) {
            return CouponStatus.LISTED;
        }
        return Integer.valueOf(3).equals(voucher.getStatus()) ? CouponStatus.EXPIRED : CouponStatus.OFF_SHELF;
    }

    private CouponStatus activityStatus(ShopCouponActivity activity, LocalDateTime now,
                                        List<Long> offerIds, Set<Long> activeOfferIds) {
        if (!Integer.valueOf(1).equals(activity.getStatus())) {
            return CouponStatus.OFF_SHELF;
        }
        if (now.isBefore(activity.getStartsAt())) {
            return CouponStatus.NOT_STARTED;
        }
        if (now.isAfter(activity.getEndsAt())) {
            return CouponStatus.EXPIRED;
        }
        return Collections.disjoint(offerIds, activeOfferIds) ? CouponStatus.NO_ACTIVE_OFFER : CouponStatus.AVAILABLE;
    }

    private CouponStatus seckillStatus(Voucher voucher, Long stock, LocalDateTime now) {
        if (voucher.getBeginTime() == null || voucher.getEndTime() == null) {
            return CouponStatus.UNKNOWN;
        }
        if (now.isBefore(voucher.getBeginTime())) {
            return CouponStatus.NOT_STARTED;
        }
        if (!now.isBefore(voucher.getEndTime())) {
            return CouponStatus.EXPIRED;
        }
        if (stock == null) {
            return CouponStatus.UNKNOWN;
        }
        return stock == 0 ? CouponStatus.SOLD_OUT : CouponStatus.AVAILABLE;
    }

    private List<Long> offerIds(List<ShopCouponActivity> scopes) {
        return scopes.stream().map(ShopCouponActivity::getOfferId).collect(Collectors.toList());
    }

    private Long effectiveStock(Integer databaseStock, Long redisStock) {
        // 下单先经过 Redis 预扣，再异步扣 MySQL。任一已确认售罄都以 0 为准。
        if ((databaseStock != null && databaseStock <= 0) || (redisStock != null && redisStock <= 0)) {
            return 0L;
        }
        return databaseStock == null || redisStock == null ? null : Math.min(databaseStock.longValue(), redisStock);
    }

    private Map<Long, Long> readSeckillStocks(List<Voucher> vouchers) {
        List<Long> ids = vouchers.stream()
                .filter(voucher -> Integer.valueOf(1).equals(voucher.getType()) && Integer.valueOf(1).equals(voucher.getStatus()))
                .map(Voucher::getId).collect(Collectors.toList());
        if (ids.isEmpty()) {
            return Collections.emptyMap();
        }
        List<String> keys = ids.stream().map(id -> RedisConstants.SECKILL_STOCK_KEY + id).collect(Collectors.toList());
        List<String> values;
        try {
            values = redis.opsForValue().multiGet(keys);
        } catch (DataAccessException exception) {
            log.warn("核验秒杀库存失败，券库存待核实", exception);
            return Collections.emptyMap();
        }

        Map<Long, Long> stock = new HashMap<>();
        if (values != null) {
            for (int i = 0; i < values.size(); i++) {
                String value = values.get(i);
                if (value == null) {
                    continue;
                }
                try {
                    stock.put(ids.get(i), Long.parseLong(value));
                } catch (NumberFormatException exception) {
                    log.warn("秒杀库存格式异常，voucherId={}", ids.get(i));
                }
            }
        }
        return stock;
    }

    private OffsetDateTime businessTime(LocalDateTime time) {
        return time == null ? null : time.atZone(businessClock.getZone()).toOffsetDateTime();
    }
}
