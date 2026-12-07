package com.hmdp.pricing;

import com.hmdp.dto.CouponCandidate;
import com.hmdp.dto.CouponSolution;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class CouponCombinationSolver {

    private static final String MERCHANT_PERCENT = "MERCHANT_PERCENT";
    private static final String VOUCHER_FIXED = "VOUCHER_FIXED";
    private static final int BASIS_POINTS_PER_WHOLE = 10000;
    private static final int EXACT_CANDIDATE_LIMIT = 16;
    private static final int COMBINATION_LIMIT = 10000;
    private static final List<String> STAGE_ORDER = Arrays.asList(
            MERCHANT_PERCENT, "MERCHANT_FIXED", "PLATFORM_FIXED", VOUCHER_FIXED);

    public boolean supportsStage(String stage) {
        return STAGE_ORDER.contains(stage);
    }

    public CouponSolution solve(long originalAmountCents, List<CouponCandidate> candidates) {
        if (originalAmountCents < 0) {
            throw new IllegalArgumentException("订单原价不能为负数");
        }

        Map<String, List<CouponCandidate>> couponsByStage = groupByStage(candidates);
        if (!STAGE_ORDER.containsAll(couponsByStage.keySet())) {
            throw new IllegalArgumentException("候选券包含不支持的优惠档位");
        }

        // 现金支出相同时保留先找到的方案，优先尝试减免比例或名义净优惠较高的券。
        for (Map.Entry<String, List<CouponCandidate>> entry : couponsByStage.entrySet()) {
            List<CouponCandidate> stageCoupons = entry.getValue();
            stageCoupons.removeIf(coupon -> originalAmountCents < coupon.getMinSpendCents() || !hasValidDiscount(coupon));
            if (MERCHANT_PERCENT.equals(entry.getKey())) {
                stageCoupons.sort(Comparator.comparingInt(CouponCandidate::getDiscountRateBps).reversed());
            } else {
                stageCoupons.sort(Comparator.comparingLong((CouponCandidate coupon) ->
                        coupon.getDiscountCents() - coupon.getPurchaseCostCents()).reversed());
            }
        }
        long eligibleCount = couponsByStage.values().stream().mapToLong(List::size).sum();
        int estimatedCombinations = estimateCombinationCount(couponsByStage);
        boolean exact = eligibleCount <= EXACT_CANDIDATE_LIMIT && estimatedCombinations <= COMBINATION_LIMIT;
        SearchState search = new SearchState(originalAmountCents, exact ? estimatedCombinations : COMBINATION_LIMIT);

        if (!exact) {
            // 先记录一组合法优惠，回溯即使很早停下也有可用结果。
            List<CouponCandidate> initialCombination = selectFirstCompatibleByStage(originalAmountCents, couponsByStage);
            tryCombination(originalAmountCents, initialCombination, search);
        }
        searchCombinations(originalAmountCents, couponsByStage, 0, new ArrayList<>(), search);
        if (exact) {
            return search.best;
        }
        return new CouponSolution(search.best.getOrderPayableCents(), search.best.getAppliedCoupons(),
                CouponSolution.Optimality.HEURISTIC, search.best.getPurchaseCostCents());
    }

    int estimateCombinationCount(Map<String, List<CouponCandidate>> couponsByStage) {
        long combinations = 1;
        for (String stage : STAGE_ORDER) {
            // 加一表示这一档可以不用券。越过上限后直接返回 10001，避免继续乘出大数。
            long choices = couponsByStage.getOrDefault(stage, Collections.emptyList()).size() + 1L;
            if (combinations > COMBINATION_LIMIT / choices) {
                return COMBINATION_LIMIT + 1;
            }
            combinations *= choices;
        }
        return (int) combinations;
    }

    private List<CouponCandidate> selectFirstCompatibleByStage(
            long originalAmountCents, Map<String, List<CouponCandidate>> couponsByStage) {
        List<CouponCandidate> selected = new ArrayList<>();
        for (String stage : STAGE_ORDER) {
            for (CouponCandidate coupon : couponsByStage.getOrDefault(stage, Collections.emptyList())) {
                selected.add(coupon);
                if (isValidCombination(originalAmountCents, selected)) {
                    break;
                }
                selected.remove(selected.size() - 1);
            }
        }
        return selected;
    }

    private void searchCombinations(long originalAmountCents, Map<String, List<CouponCandidate>> couponsByStage,
                                    int stageIndex, List<CouponCandidate> selectedCoupons, SearchState search) {
        if (search.remainingCombinations == 0) {
            return;
        }
        if (stageIndex == STAGE_ORDER.size()) {
            tryCombination(originalAmountCents, selectedCoupons, search);
            return;
        }

        // 逐张尝试当前档的券，最后尝试跳过这一档。
        String stage = STAGE_ORDER.get(stageIndex);
        for (CouponCandidate coupon : couponsByStage.getOrDefault(stage, Collections.emptyList())) {
            selectedCoupons.add(coupon);
            searchCombinations(originalAmountCents, couponsByStage, stageIndex + 1, selectedCoupons, search);
            // 撤销本次选券，下一条路线从相同的状态开始。
            selectedCoupons.remove(selectedCoupons.size() - 1);
            if (search.remainingCombinations == 0) {
                return;
            }
        }
        searchCombinations(originalAmountCents, couponsByStage, stageIndex + 1, selectedCoupons, search);
    }

    private void tryCombination(long originalAmountCents, List<CouponCandidate> selectedCoupons, SearchState search) {
        // 合法和不合法的完整组合都计入预算。
        search.remainingCombinations--;
        if (isValidCombination(originalAmountCents, selectedCoupons)) {
            CouponSolution solution = calculateCombination(originalAmountCents, selectedCoupons);
            // 先减后比，避免给高价且不划算的组合求和时溢出。
            long remainingBudget = search.best.getTotalCashOutlayCents() - solution.getOrderPayableCents();
            if (solution.getPurchaseCostCents() < remainingBudget) {
                search.best = solution;
            }
        }
    }

    private static class SearchState {
        private CouponSolution best;
        private int remainingCombinations;

        private SearchState(long originalAmountCents, int remainingCombinations) {
            this.best = new CouponSolution(originalAmountCents, Collections.emptyList());
            this.remainingCombinations = remainingCombinations;
        }
    }

    /** 同一优惠档位的候选券放在同一个列表里。 */
    Map<String, List<CouponCandidate>> groupByStage(List<CouponCandidate> candidates) {
        Map<String, List<CouponCandidate>> couponsByStage = new HashMap<>();
        for (CouponCandidate coupon : candidates) {
            String stage = coupon.getDiscountStage();
            // 第一次遇到这个档位时建列表，以后出现同档券时复用它。
            List<CouponCandidate> stageCoupons = couponsByStage.computeIfAbsent(stage, key -> new ArrayList<>());
            stageCoupons.add(coupon);
        }
        return couponsByStage;
    }

    /** 检查一组已选优惠券的门槛、档位和互斥组。 */
    boolean isValidCombination(long originalAmountCents, List<CouponCandidate> selectedCoupons) {
        if (originalAmountCents < 0 || selectedCoupons == null) {
            return false;
        }

        Set<String> usedStages = new HashSet<>();
        Set<String> usedExclusiveGroups = new HashSet<>();
        for (CouponCandidate coupon : selectedCoupons) {
            // 每张券都以抵扣前的订单原价判断满减门槛。
            if (coupon == null || originalAmountCents < coupon.getMinSpendCents()) {
                return false;
            }

            String stage = coupon.getDiscountStage();
            // Set.add 在值重复时返回 false，所以同一个优惠档位只能登记一次。
            if (!supportsStage(stage) || !hasValidDiscount(coupon) || !usedStages.add(stage)) {
                return false;
            }

            String exclusiveGroup = coupon.getExclusiveGroup();
            // 没有互斥组的券跳过登记。同一组即使跨档，重复登记也会判定为冲突。
            if (exclusiveGroup != null && !usedExclusiveGroups.add(exclusiveGroup)) {
                return false;
            }
        }
        return true;
    }

    /** 按优惠档位顺序计算已经过校验的一组优惠券。 */
    CouponSolution calculateCombination(long originalAmountCents, List<CouponCandidate> orderedCoupons) {
        // 从订单原价开始，每用一张券就更新剩余应付金额。
        long payableCents = originalAmountCents;
        long purchaseCostCents = 0;
        List<CouponSolution.AppliedCoupon> appliedCoupons = new ArrayList<>();
        for (CouponCandidate coupon : orderedCoupons) {
            if (payableCents == 0) {
                break;
            }

            // 固定券按面额抵扣，折扣券按当前应付金额乘减免比例。
            long actualDiscountCents = Math.min(discountFor(coupon, payableCents), payableCents);
            if (actualDiscountCents <= 0) {
                continue;
            }

            payableCents -= actualDiscountCents;
            purchaseCostCents += coupon.getPurchaseCostCents();
            // 明细记录本单实际抵扣的金额，方便按券复算应付。
            appliedCoupons.add(new CouponSolution.AppliedCoupon(coupon.getCouponId(), actualDiscountCents));
        }
        return new CouponSolution(payableCents, appliedCoupons, CouponSolution.Optimality.EXACT, purchaseCostCents);
    }

    private boolean hasValidDiscount(CouponCandidate coupon) {
        long purchaseCostCents = coupon.getPurchaseCostCents();
        if (purchaseCostCents < 0 || (purchaseCostCents > 0 && !VOUCHER_FIXED.equals(coupon.getDiscountStage()))) {
            return false;
        }
        if (MERCHANT_PERCENT.equals(coupon.getDiscountStage())) {
            Integer rateBps = coupon.getDiscountRateBps();
            return rateBps != null && rateBps > 0 && rateBps <= BASIS_POINTS_PER_WHOLE;
        }
        return coupon.getDiscountCents() > 0;
    }

    private long discountFor(CouponCandidate coupon, long payableCents) {
        if (MERCHANT_PERCENT.equals(coupon.getDiscountStage())) {
            // 用十进制计算避免浮点误差，减免额不足一分时舍去小数部分。
            return BigDecimal.valueOf(payableCents)
                    .multiply(BigDecimal.valueOf(coupon.getDiscountRateBps()))
                    .divide(BigDecimal.valueOf(BASIS_POINTS_PER_WHOLE), 0, RoundingMode.DOWN)
                    .longValueExact();
        }
        return coupon.getDiscountCents();
    }
}
