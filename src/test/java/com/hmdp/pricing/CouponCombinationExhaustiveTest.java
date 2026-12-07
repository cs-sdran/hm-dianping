package com.hmdp.pricing;

import com.hmdp.dto.CouponCandidate;
import com.hmdp.dto.CouponSolution;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CouponCombinationExhaustiveTest {
    private static final List<String> STAGE_ORDER = Arrays.asList(
            "MERCHANT_PERCENT", "MERCHANT_FIXED", "PLATFORM_FIXED", "VOUCHER_FIXED");

    @Test
    void matchesIndependentSubsetSearchForSeededBaskets() {
        CouponCombinationSolver solver = new CouponCombinationSolver();
        Random random = new Random(20261128L);
        for (int caseIndex = 0; caseIndex < 250; caseIndex++) {
            int originalAmountCents = random.nextInt(30001);
            List<CouponCandidate> candidates = createCandidates(random, caseIndex % 10, originalAmountCents);

            List<CouponSolution> expected = findOptimalSubsets(originalAmountCents, candidates);
            CouponSolution actual = solver.solve(originalAmountCents, candidates);
            String context = "场景=" + caseIndex + "，原价=" + originalAmountCents + "，候选券=" + candidates;

            assertEquals(expected.get(0).getOrderPayableCents(), actual.getOrderPayableCents(), context);
            assertTrue(expected.contains(actual), () -> context + "，逐券抵扣不属于任何合法最优方案，实际=" + actual);
        }
    }

    private List<CouponCandidate> createCandidates(Random random, int count, int originalAmountCents) {
        List<CouponCandidate> candidates = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            String stage = STAGE_ORDER.get(random.nextInt(STAGE_ORDER.size()));
            int minSpend = random.nextBoolean() ? originalAmountCents : random.nextInt(40001);
            int group = random.nextInt(4);
            String exclusiveGroup = group == 0 ? null : "G" + group;
            if ("MERCHANT_PERCENT".equals(stage)) {
                candidates.add(new CouponCandidate(index + 1L, stage, minSpend, 0L,
                        exclusiveGroup, random.nextInt(10000) + 1));
            } else {
                candidates.add(new CouponCandidate(index + 1L, stage, minSpend,
                        random.nextInt(35000) + 1L, exclusiveGroup));
            }
        }
        return candidates;
    }

    private List<CouponSolution> findOptimalSubsets(long originalAmountCents, List<CouponCandidate> candidates) {
        List<CouponSolution> best = new ArrayList<>();
        long lowestPayable = originalAmountCents;
        // 第 i 位表示是否选第 i 张券，mask 为 0 时表示空组合。
        int subsetCount = 1 << candidates.size();
        for (int mask = 0; mask < subsetCount; mask++) {
            CouponSolution result = priceSubset(originalAmountCents, candidates, mask);
            if (result == null || result.getOrderPayableCents() > lowestPayable) {
                continue;
            }
            if (result.getOrderPayableCents() < lowestPayable) {
                lowestPayable = result.getOrderPayableCents();
                best.clear();
            }
            best.add(result);
        }
        return best;
    }

    private CouponSolution priceSubset(long originalAmountCents, List<CouponCandidate> candidates, int mask) {
        CouponCandidate[] selectedByStage = new CouponCandidate[STAGE_ORDER.size()];
        Set<String> usedGroups = new HashSet<>();
        for (int index = 0; index < candidates.size(); index++) {
            if ((mask & (1 << index)) == 0) {
                continue;
            }
            CouponCandidate coupon = candidates.get(index);
            int stageIndex = STAGE_ORDER.indexOf(coupon.getDiscountStage());
            String group = coupon.getExclusiveGroup();
            if (originalAmountCents < coupon.getMinSpendCents() || selectedByStage[stageIndex] != null
                    || (group != null && !usedGroups.add(group))) {
                return null;
            }
            selectedByStage[stageIndex] = coupon;
        }

        long payable = originalAmountCents;
        List<CouponSolution.AppliedCoupon> applied = new ArrayList<>();
        for (CouponCandidate coupon : selectedByStage) {
            if (coupon == null) {
                continue;
            }
            // 测试金额不超过 30000 分，可用整数乘除独立校验生产的十进制计算。
            long discount = "MERCHANT_PERCENT".equals(coupon.getDiscountStage())
                    ? payable * coupon.getDiscountRateBps() / 10000
                    : Math.min(payable, coupon.getDiscountCents());
            if (discount > 0) {
                payable -= discount;
                applied.add(new CouponSolution.AppliedCoupon(coupon.getCouponId(), discount));
            }
        }
        return new CouponSolution(payable, applied);
    }
}
