package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdp.dto.CouponCandidate;
import com.hmdp.dto.CouponSolution;
import com.hmdp.dto.PaidVoucherQuoteOption;
import com.hmdp.dto.QuoteComparisonItem;
import com.hmdp.dto.QuoteDiff;
import com.hmdp.dto.QuoteRequest;
import com.hmdp.dto.QuoteResponse;
import com.hmdp.dto.Result;
import com.hmdp.dto.VoucherBreakdown;
import com.hmdp.entity.CheckoutQuote;
import com.hmdp.entity.CouponActivity;
import com.hmdp.entity.CouponClaimBatch;
import com.hmdp.entity.CouponClaimItem;
import com.hmdp.entity.GroupOffer;
import com.hmdp.entity.UserCoupon;
import com.hmdp.mapper.CheckoutQuoteMapper;
import com.hmdp.mapper.CouponActivityMapper;
import com.hmdp.mapper.CouponClaimItemMapper;
import com.hmdp.pricing.CouponCombinationSolver;
import com.hmdp.service.ICouponActivityService;
import com.hmdp.service.ICouponClaimBatchService;
import com.hmdp.service.IGroupOfferService;
import com.hmdp.service.IQuoteService;
import com.hmdp.service.IUserCouponService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import javax.annotation.Resource;

@Service
public class QuoteServiceImpl implements IQuoteService {

    private static final Duration QUOTE_VALIDITY = Duration.ofMinutes(5);
    private static final int MAX_COMPARED_OFFERS = 10;

    private final CouponCombinationSolver couponSolver = new CouponCombinationSolver();

    @Resource
    private IGroupOfferService groupOfferService;

    @Resource
    private ICouponActivityService couponActivityService;

    @Resource
    private CouponActivityMapper couponActivityMapper;

    @Resource
    private Clock businessClock;

    @Resource
    private CheckoutQuoteMapper checkoutQuoteMapper;

    @Resource
    private ObjectMapper objectMapper;

    @Resource
    private ICouponClaimBatchService couponClaimBatchService;

    @Resource
    private CouponClaimItemMapper couponClaimItemMapper;

    @Resource
    private IUserCouponService userCouponService;

    @Override
    @Transactional
    public Result createQuote(QuoteRequest request, Long userId) {
        if (userId == null || userId <= 0) {
            return Result.fail("请先登录");
        }
        return createQuoteAt(request, userId, quoteTime());
    }

    @Override
    @Transactional
    public Result compareQuotes(List<QuoteRequest> requests, Long userId) {
        if (userId == null || userId <= 0) {
            return Result.fail("请先登录");
        }
        if (requests == null || requests.size() < 2 || requests.size() > MAX_COMPARED_OFFERS) {
            return Result.fail("请选择 2 到 10 个套餐方案进行比较");
        }
        OffsetDateTime quotedAt = quoteTime();
        List<QuoteComparisonItem> quotes = new ArrayList<>();
        for (QuoteRequest request : requests) {
            Result result = createQuoteAt(request, userId, quotedAt);
            quotes.add(new QuoteComparisonItem(request == null ? null : request.getOfferId(),
                    request == null ? null : request.getQuantity(), (QuoteResponse) result.getData(), result.getErrorMsg()));
        }
        return Result.ok(quotes);
    }

    private Result createQuoteAt(QuoteRequest request, Long userId, OffsetDateTime quotedAt) {
        if (request == null || request.getOfferId() == null || request.getOfferId() <= 0) {
            return Result.fail("套餐ID必须大于零");
        }
        Integer quantity = request.getQuantity();
        if (quantity == null || quantity <= 0) {
            return Result.fail("购买数量必须大于零");
        }

        GroupOffer groupOffer = groupOfferService.getById(request.getOfferId());
        if (groupOffer == null || !Integer.valueOf(1).equals(groupOffer.getStatus())) {
            return Result.fail("套餐不存在或已下架");
        }

        long originalAmountCents;
        try {
            originalAmountCents = Math.multiplyExact(groupOffer.getPriceCents(), quantity.longValue());
        } catch (ArithmeticException exception) {
            return Result.fail("订单金额超出可报价范围");
        }

        Result result = couponActivityService.selectByOfferId(request.getOfferId());
        if (!Boolean.TRUE.equals(result.getSuccess())) {
            return Result.fail(result.getErrorMsg());
        }
        @SuppressWarnings("unchecked")
        List<CouponActivity> coupons = (List<CouponActivity>) result.getData();

        QuoteResponse quoteResponse = calculateQuote(coupons, groupOffer.getId(), quantity, userId,
                originalAmountCents, quotedAt, true);
        CheckoutQuote snapshot = buildSnapshot(quoteResponse, groupOffer, quantity, userId, quotedAt);
        if (checkoutQuoteMapper.insert(snapshot) != 1) {
            return Result.fail("报价保存失败");
        }
        return Result.ok(quoteResponse);
    }

    @Override
    @Transactional
    public Result requoteAfterClaim(Long batchId, Long userId) {
        if (userId == null || userId <= 0) {
            return Result.fail("请先登录");
        }
        if (batchId == null || batchId <= 0) {
            return Result.fail("批次不存在");
        }
        CouponClaimBatch couponClaimBatch = couponClaimBatchService.query()
                .eq("id", batchId)
                .eq("user_id", userId)
                .one();
        if (couponClaimBatch == null) {
            return Result.fail("批次不存在");
        }
        if ("processing".equals(couponClaimBatch.getStatus())) {
            return Result.fail("领券批次正在处理，请稍后重试");
        }

        return repriceOwnedCoupons(couponClaimBatch.getQuoteId(), userId, batchId);
    }

    @Override
    @Transactional
    public Result verifyQuote(String quoteId, Long userId) {
        if (userId == null || userId <= 0) {
            return Result.fail("请先登录");
        }
        return repriceOwnedCoupons(quoteId, userId, null);
    }

    private Result repriceOwnedCoupons(String quoteId, Long userId, Long batchId) {
        CheckoutQuote quote = checkoutQuoteMapper.selectById(quoteId);
        if (quote == null || !userId.equals(quote.getUserId())) {
            return Result.fail("报价不存在");
        }
        GroupOffer groupOffer = groupOfferService.getById(quote.getOfferId());
        if (groupOffer == null || !Integer.valueOf(1).equals(groupOffer.getStatus())) {
            return Result.fail("套餐不存在或已下架");
        }

        long originalAmountCents;
        try {
            originalAmountCents = Math.multiplyExact(groupOffer.getPriceCents(), quote.getQuantity().longValue());
        } catch (ArithmeticException exception) {
            return Result.fail("订单金额超出可报价范围");
        }

        Result result = couponActivityService.selectByOfferId(groupOffer.getId());
        if (!Boolean.TRUE.equals(result.getSuccess())) {
            return Result.fail(result.getErrorMsg());
        }
        @SuppressWarnings("unchecked")
        List<CouponActivity> scopedCoupons = (List<CouponActivity>) result.getData();

        // 批次明细用于解释领取结果，抵扣资格以用户当前券包为准。
        OffsetDateTime quotedAt = quoteTime();
        QuoteResponse previousQuote = readSnapshot(quote);
        QuoteResponse newQuote = calculateQuote(scopedCoupons, groupOffer.getId(), quote.getQuantity(), userId,
                originalAmountCents, quotedAt, false);
        List<QuoteDiff.Change> changes = describeChanges(quote, previousQuote, newQuote, groupOffer,
                scopedCoupons, batchId, quotedAt.toLocalDateTime());

        CheckoutQuote snapshot = buildSnapshot(newQuote, groupOffer, quote.getQuantity(), userId, quotedAt);
        if (checkoutQuoteMapper.insert(snapshot) != 1) {
            return Result.fail("报价保存失败");
        }
        long delta = newQuote.getOrderPayableCents() - previousQuote.getOrderPayableCents();
        return Result.ok(new QuoteDiff(batchId, previousQuote, newQuote, delta, changes));
    }

    private OffsetDateTime quoteTime() {
        return OffsetDateTime.now(businessClock).truncatedTo(ChronoUnit.SECONDS);
    }

    private QuoteResponse calculateQuote(List<CouponActivity> coupons, long offerId, int quantity, long userId,
                                         long originalAmountCents, OffsetDateTime quotedAt, boolean includeUnowned) {
        LocalDateTime now = quotedAt.toLocalDateTime();
        Map<Long, UserCoupon> wallet = userCouponService.listByUserId(userId).stream()
                .collect(Collectors.toMap(UserCoupon::getCouponActivityId, Function.identity()));
        Map<Long, PaidVoucherQuoteOption> purchasable = includeUnowned
                ? couponActivityMapper.selectPaidQuoteOptions(offerId, userId, now).stream()
                        .collect(Collectors.toMap(PaidVoucherQuoteOption::getActivityId, Function.identity()))
                : Collections.emptyMap();
        List<CouponCandidate> candidates = new ArrayList<>();
        Map<Long, CouponActivity> activitiesById = new HashMap<>();
        for (CouponActivity coupon : coupons) {
            if (!couponSolver.supportsStage(coupon.getDiscountStage())
                    || !meetsCouponRules(coupon, originalAmountCents, now)) {
                continue;
            }

            UserCoupon heldCoupon = wallet.get(coupon.getId());
            PaidVoucherQuoteOption purchaseOption = null;
            if (heldCoupon != null) {
                if (!"AVAILABLE".equals(heldCoupon.getStatus())) {
                    continue;
                }
            } else if (!includeUnowned) {
                continue;
            } else if (coupon.getSeckillVoucherId() != null) {
                purchaseOption = purchasable.get(coupon.getId());
                if (purchaseOption == null) {
                    continue;
                }
            } else if (coupon.getStock() <= 0) {
                continue;
            }

            long purchaseCost = purchaseOption == null ? 0L : purchaseOption.getPurchaseCostCents();
            candidates.add(new CouponCandidate(coupon.getId(), coupon.getDiscountStage(),
                    coupon.getMinSpendCents(), coupon.getDiscountCents(), coupon.getExclusiveGroup(),
                    coupon.getDiscountRateBps(), purchaseCost));
            activitiesById.put(coupon.getId(), coupon);
        }

        CouponSolution solution = couponSolver.solve(originalAmountCents, candidates);
        List<VoucherBreakdown> breakdownList = new ArrayList<>();
        for (CouponSolution.AppliedCoupon applied : solution.getAppliedCoupons()) {
            CouponActivity activity = activitiesById.get(applied.getCouponId());
            boolean owned = wallet.containsKey(applied.getCouponId());
            PaidVoucherQuoteOption purchaseOption = owned ? null : purchasable.get(applied.getCouponId());
            VoucherBreakdown voucherBreakdown = new VoucherBreakdown();
            voucherBreakdown.setCouponId(applied.getCouponId());
            voucherBreakdown.setDiscountCents(applied.getDiscountCents());
            voucherBreakdown.setRequiresClaim(!owned && activity.getSeckillVoucherId() == null);
            voucherBreakdown.setRequiresPurchase(purchaseOption != null);
            voucherBreakdown.setSeckillVoucherId(activity.getSeckillVoucherId());
            if (purchaseOption != null) {
                voucherBreakdown.setPurchaseCostCents(purchaseOption.getPurchaseCostCents());
                if (purchaseOption.getPendingOrderId() != null) {
                    voucherBreakdown.setPendingOrderId(purchaseOption.getPendingOrderId().toString());
                }
            }
            voucherBreakdown.setRuleVersion(activity.getRuleVersion());
            breakdownList.add(voucherBreakdown);
        }

        QuoteResponse quoteResponse = new QuoteResponse();
        quoteResponse.setQuoteId(UUID.randomUUID().toString());
        quoteResponse.setOfferId(offerId);
        quoteResponse.setQuantity(quantity);
        quoteResponse.setExpiresAt(quotedAt.plus(QUOTE_VALIDITY));
        quoteResponse.setOriginalAmountCents(originalAmountCents);
        quoteResponse.setOrderPayableCents(solution.getOrderPayableCents());
        quoteResponse.setPurchaseCostCents(solution.getPurchaseCostCents());
        quoteResponse.setTotalCashOutlayCents(solution.getTotalCashOutlayCents());
        quoteResponse.setOptimality(solution.getOptimality().getValue());
        quoteResponse.setCouponBreakdown(breakdownList);
        return quoteResponse;
    }

    private List<QuoteDiff.Change> describeChanges(CheckoutQuote snapshot, QuoteResponse previousQuote,
                                                  QuoteResponse newQuote, GroupOffer groupOffer,
                                                  List<CouponActivity> scopedCoupons, Long batchId, LocalDateTime now) {
        List<QuoteDiff.Change> changes = new ArrayList<>();
        if (!now.isBefore(snapshot.getExpiresAt())) {
            changes.add(new QuoteDiff.Change("QUOTE_EXPIRED", null, null, null));
        }
        if (!Objects.equals(snapshot.getPriceVersion(), groupOffer.getPriceVersion())
                || !Objects.equals(snapshot.getUnitPriceCents(), groupOffer.getPriceCents())) {
            changes.add(new QuoteDiff.Change("PRICE_CHANGED", null, null, null));
        }

        Map<Long, CouponActivity> activities = scopedCoupons.stream()
                .collect(Collectors.toMap(CouponActivity::getId, Function.identity()));
        Map<Long, VoucherBreakdown> recalculated = newQuote.getCouponBreakdown().stream()
                .collect(Collectors.toMap(VoucherBreakdown::getCouponId, Function.identity()));
        Set<Long> soldOutIds = batchId == null ? Collections.emptySet()
                : couponClaimItemMapper.selectList(new QueryWrapper<CouponClaimItem>()
                        .eq("batch_id", batchId).eq("status", "failed").eq("failure_code", "COUPON_SOLD_OUT"))
                .stream().map(CouponClaimItem::getCouponActivityId).collect(Collectors.toSet());

        for (VoucherBreakdown previous : previousQuote.getCouponBreakdown()) {
            Long couponId = previous.getCouponId();
            Long oldDiscount = previous.getDiscountCents();
            VoucherBreakdown current = recalculated.remove(couponId);
            CouponActivity activity = activities.get(couponId);
            Long newDiscount = current == null ? Long.valueOf(0) : current.getDiscountCents();

            boolean ruleChanged = activity != null && !Objects.equals(previous.getRuleVersion(), activity.getRuleVersion());
            if (ruleChanged) {
                changes.add(new QuoteDiff.Change("RULE_CHANGED", couponId, oldDiscount, newDiscount));
            }
            if (current == null) {
                String code = soldOutIds.contains(couponId) ? "COUPON_SOLD_OUT" : "COUPON_UNAVAILABLE";
                changes.add(new QuoteDiff.Change(code, couponId, oldDiscount, newDiscount));
            } else if (!ruleChanged && !Objects.equals(oldDiscount, newDiscount)) {
                changes.add(new QuoteDiff.Change("COUPON_DISCOUNT_CHANGED", couponId, oldDiscount, newDiscount));
            }
            if (current != null && previous.isRequiresPurchase()) {
                changes.add(new QuoteDiff.Change("COUPON_PURCHASE_COMPLETED", couponId, oldDiscount, newDiscount));
            }
        }
        // 按新报价的抵扣顺序展示新加入的券。
        for (VoucherBreakdown current : newQuote.getCouponBreakdown()) {
            if (recalculated.containsKey(current.getCouponId())) {
                changes.add(new QuoteDiff.Change("COUPON_ADDED", current.getCouponId(), 0L, current.getDiscountCents()));
            }
        }
        return changes;
    }

    private QuoteResponse readSnapshot(CheckoutQuote snapshot) {
        QuoteResponse response = new QuoteResponse();
        response.setQuoteId(snapshot.getQuoteId());
        response.setOfferId(snapshot.getOfferId());
        response.setQuantity(snapshot.getQuantity());
        response.setExpiresAt(snapshot.getExpiresAt().atZone(businessClock.getZone()).toOffsetDateTime());
        response.setOriginalAmountCents(snapshot.getOriginalAmountCents());
        response.setOrderPayableCents(snapshot.getOrderPayableCents());
        response.setTotalCashOutlayCents(snapshot.getTotalCashOutlayCents());
        response.setPurchaseCostCents(snapshot.getTotalCashOutlayCents() - snapshot.getOrderPayableCents());
        response.setOptimality(snapshot.getOptimality());
        try {
            response.setCouponBreakdown(objectMapper.readValue(snapshot.getCouponBreakdown(),
                    new TypeReference<List<VoucherBreakdown>>() { }));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("反序列化报价明细失败", exception);
        }
        return response;
    }

    private CheckoutQuote buildSnapshot(QuoteResponse response, GroupOffer offer, int quantity,
                                        long userId, OffsetDateTime quotedAt) {
        CheckoutQuote snapshot = new CheckoutQuote();
        snapshot.setQuoteId(response.getQuoteId());
        snapshot.setUserId(userId);
        snapshot.setOfferId(offer.getId());
        snapshot.setQuantity(quantity);
        snapshot.setUnitPriceCents(offer.getPriceCents());
        snapshot.setPriceVersion(offer.getPriceVersion());
        snapshot.setOriginalAmountCents(response.getOriginalAmountCents());
        snapshot.setOrderPayableCents(response.getOrderPayableCents());
        snapshot.setTotalCashOutlayCents(response.getTotalCashOutlayCents());
        snapshot.setOptimality(response.getOptimality());
        snapshot.setCreatedAt(quotedAt.toLocalDateTime());
        snapshot.setExpiresAt(response.getExpiresAt().toLocalDateTime());
        // 固化已经返回的抵扣额和规则版本，后续可按这份快照复算。
        try {
            snapshot.setCouponBreakdown(objectMapper.writeValueAsString(response.getCouponBreakdown()));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("序列化报价明细失败", exception);
        }
        return snapshot;
    }

    private boolean meetsCouponRules(CouponActivity coupon, long originalAmountCents, LocalDateTime now) {
        return Integer.valueOf(1).equals(coupon.getStatus())
                && !now.isBefore(coupon.getStartsAt())
                && !now.isAfter(coupon.getEndsAt())
                && originalAmountCents >= coupon.getMinSpendCents();
    }
}
