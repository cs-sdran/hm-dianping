package com.hmdp.pricing;

import com.hmdp.dto.CouponCandidate;
import com.hmdp.dto.CouponSolution;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CouponCombinationSolverTest {
    private final CouponCombinationSolver solver = new CouponCombinationSolver();
    private final CouponCandidate couponA = new CouponCandidate(1L, "MERCHANT_FIXED", 20000L, 3000L, "G1");
    private final CouponCandidate couponB = new CouponCandidate(2L, "MERCHANT_FIXED", 20000L, 2000L, null);
    private final CouponCandidate couponC = new CouponCandidate(3L, "PLATFORM_FIXED", 20000L, 2000L, "G1");

    @Test
    void usesHeuristicModeAboveSixteenEligibleCoupons() {
        List<CouponCandidate> candidates = new ArrayList<>();
        for (int index = 1; index <= 16; index++) {
            candidates.add(new CouponCandidate((long) index, "MERCHANT_FIXED", 0L, index, null));
        }
        assertEquals(CouponSolution.Optimality.EXACT, solver.solve(100L, candidates).getOptimality());

        candidates.add(new CouponCandidate(17L, "MERCHANT_FIXED", 101L, 99L, null));
        assertEquals(CouponSolution.Optimality.EXACT, solver.solve(100L, candidates).getOptimality());

        candidates.add(new CouponCandidate(18L, "MERCHANT_FIXED", 0L, 30L, null));
        CouponSolution heuristic = solver.solve(100L, candidates);
        assertEquals(CouponSolution.Optimality.HEURISTIC, heuristic.getOptimality());
        assertEquals(70L, heuristic.getOrderPayableCents());
    }

    @Test
    void estimatesCombinationLimitWithoutOverflow() {
        assertEquals(6, solver.estimateCombinationCount(solver.groupByStage(Arrays.asList(couponA, couponB, couponC))));
        Map<String, List<CouponCandidate>> grouped = new HashMap<>();
        for (String stage : Arrays.asList("MERCHANT_PERCENT", "MERCHANT_FIXED", "PLATFORM_FIXED", "VOUCHER_FIXED")) {
            grouped.put(stage, Collections.nCopies(9, couponA));
        }
        assertEquals(10000, solver.estimateCombinationCount(grouped));

        grouped.put("VOUCHER_FIXED", Collections.nCopies(10, couponA));
        assertEquals(10001, solver.estimateCombinationCount(grouped));
        grouped.put("MERCHANT_PERCENT", Collections.nCopies(Integer.MAX_VALUE, couponA));
        assertEquals(10001, solver.estimateCombinationCount(grouped));
    }

    @Test
    void stopsAtTheCombinationLimitAndKeepsACompatibleFallback() {
        CouponCandidate largerPercent = new CouponCandidate(1L, "MERCHANT_PERCENT", 0L, 0L, "G1", 1000);
        CouponCandidate smallerPercent = new CouponCandidate(2L, "MERCHANT_PERCENT", 0L, 0L, null, 500);
        List<CouponCandidate> candidates = new ArrayList<>(Arrays.asList(largerPercent, smallerPercent));
        for (int index = 0; index < 22; index++) {
            candidates.add(new CouponCandidate(100L + index, "MERCHANT_FIXED", 0L, 4000L, "G1"));
            candidates.add(new CouponCandidate(200L + index, "PLATFORM_FIXED", 0L, 1000L, null));
            candidates.add(new CouponCandidate(300L + index, "VOUCHER_FIXED", 0L, 1000L, null));
        }

        CouponSolution heuristic = solver.solve(28000L, candidates);

        // 先试大的折扣券时，仅与商家档冲突的完整组合就超过 10000 种。
        assertEquals(CouponSolution.Optimality.HEURISTIC, heuristic.getOptimality());
        assertEquals(23200L, heuristic.getOrderPayableCents());
        assertEquals(Arrays.asList(new CouponSolution.AppliedCoupon(1L, 2800L),
                new CouponSolution.AppliedCoupon(200L, 1000L), new CouponSolution.AppliedCoupon(300L, 1000L)),
                heuristic.getAppliedCoupons());

        CouponSolution later = solver.solve(28000L, Arrays.asList(smallerPercent,
                candidates.get(2), candidates.get(3), candidates.get(4)));
        assertEquals(20600L, later.getOrderPayableCents());
    }

    @Test
    void keepsTheNoCouponBaselineWhenHeuristicDiscountsRoundToZero() {
        List<CouponCandidate> candidates = new ArrayList<>();
        for (int index = 1; index <= 17; index++) {
            candidates.add(new CouponCandidate((long) index, "MERCHANT_PERCENT", 0L, 0L, null, 1));
        }

        CouponSolution solution = solver.solve(1L, candidates);

        assertEquals(CouponSolution.Optimality.HEURISTIC, solution.getOptimality());
        assertEquals(1L, solution.getOrderPayableCents());
        assertTrue(solution.getAppliedCoupons().isEmpty());
    }

    @Test
    void findsTheCheapestCompatibleCombination() {
        CouponSolution solution = solver.solve(28000L, Arrays.asList(couponC, couponA, couponB));

        assertEquals(24000L, solution.getOrderPayableCents());
        assertEquals(Arrays.asList(new CouponSolution.AppliedCoupon(2L, 2000L),
                new CouponSolution.AppliedCoupon(3L, 2000L)), solution.getAppliedCoupons());
    }

    @Test
    void keepsTheOriginalAmountWhenNoCouponMeetsTheThreshold() {
        CouponSolution solution = solver.solve(19999L, Arrays.asList(couponA, couponB, couponC));

        assertEquals(19999L, solution.getOrderPayableCents());
        assertTrue(solution.getAppliedCoupons().isEmpty());
    }

    @Test
    void preservesOriginalCouponPriorityWhenPayableIsTied() {
        CouponCandidate smallerMerchant = new CouponCandidate(4L, "MERCHANT_FIXED", 0L, 2000L, null);
        CouponCandidate largerMerchant = new CouponCandidate(5L, "MERCHANT_FIXED", 0L, 3000L, null);
        CouponCandidate platform = new CouponCandidate(6L, "PLATFORM_FIXED", 0L, 4000L, null);

        CouponSolution solution = solver.solve(2000L, Arrays.asList(smallerMerchant, platform, largerMerchant));

        assertEquals(0L, solution.getOrderPayableCents());
        assertEquals(Collections.singletonList(new CouponSolution.AppliedCoupon(5L, 2000L)),
                solution.getAppliedCoupons());
    }

    @Test
    void appliesFourStagesInOrderAndRoundsPercentageDiscountDownToCents() {
        CouponCandidate percentage = new CouponCandidate(4L, "MERCHANT_PERCENT", 28000L, 0L, null, 1000);
        CouponCandidate merchant = new CouponCandidate(5L, "MERCHANT_FIXED", 28000L, 1000L, null);
        CouponCandidate platform = new CouponCandidate(6L, "PLATFORM_FIXED", 28000L, 2000L, null);
        CouponCandidate voucher = new CouponCandidate(7L, "VOUCHER_FIXED", 28000L, 500L, null);

        CouponSolution solution = solver.solve(28005L, Arrays.asList(voucher, platform, merchant, percentage));

        assertEquals(21705L, solution.getOrderPayableCents());
        assertEquals(Arrays.asList(new CouponSolution.AppliedCoupon(4L, 2800L),
                new CouponSolution.AppliedCoupon(5L, 1000L), new CouponSolution.AppliedCoupon(6L, 2000L),
                new CouponSolution.AppliedCoupon(7L, 500L)), solution.getAppliedCoupons());
    }

    @Test
    void ignoresPercentageCouponsWithoutAValidRate() {
        CouponCandidate missing = new CouponCandidate(4L, "MERCHANT_PERCENT", 0L, 0L, null);
        CouponCandidate excessive = new CouponCandidate(5L, "MERCHANT_PERCENT", 0L, 0L, null, 10001);

        CouponSolution solution = solver.solve(28000L, Arrays.asList(missing, excessive));

        assertEquals(28000L, solution.getOrderPayableCents());
        assertTrue(solution.getAppliedCoupons().isEmpty());
    }

    @Test
    void calculatesFullPercentageDiscountWithoutOverflow() {
        CouponCandidate percentage = new CouponCandidate(4L, "MERCHANT_PERCENT", 0L, 0L, null, 10000);

        CouponSolution solution = solver.solve(Long.MAX_VALUE, Collections.singletonList(percentage));

        assertEquals(0L, solution.getOrderPayableCents());
        assertEquals(Long.MAX_VALUE, solution.getAppliedCoupons().get(0).getDiscountCents());
    }

    @Test
    void groupsCandidatesByDiscountStage() {
        Map<String, List<CouponCandidate>> grouped = solver.groupByStage(Arrays.asList(couponA, couponC, couponB));

        assertEquals(2, grouped.size());
        assertEquals(Arrays.asList(couponA, couponB), grouped.get("MERCHANT_FIXED"));
        assertEquals(Collections.singletonList(couponC), grouped.get("PLATFORM_FIXED"));
    }

    @Test
    void rejectsTwoCouponsInTheSameStage() {
        assertFalse(solver.isValidCombination(28000L, Arrays.asList(couponA, couponB)));
    }

    @Test
    void rejectsTheSameExclusiveGroupAcrossStages() {
        assertFalse(solver.isValidCombination(28000L, Arrays.asList(couponA, couponC)));
    }

    @Test
    void acceptsCompatibleCouponsAndChecksBothAgainstTheOriginalAmount() {
        assertTrue(solver.isValidCombination(28000L, Arrays.asList(couponB, couponC)));
        assertTrue(solver.isValidCombination(20000L, Arrays.asList(couponB, couponC)));
        assertFalse(solver.isValidCombination(19999L, Arrays.asList(couponB, couponC)));
    }

    @Test
    void acceptsCheckoutWithoutCoupons() {
        assertTrue(solver.isValidCombination(28000L, Collections.emptyList()));
        CouponSolution solution = solver.solve(28000L, Collections.emptyList());
        assertEquals(28000L, solution.getOrderPayableCents());
        assertTrue(solution.getAppliedCoupons().isEmpty());
    }

    @Test
    void calculatesPayableAndDetailsForCompatibleCoupons() {
        CouponSolution solution = solver.calculateCombination(28000L, Arrays.asList(couponB, couponC));

        assertEquals(24000L, solution.getOrderPayableCents());
        assertEquals(Arrays.asList(new CouponSolution.AppliedCoupon(2L, 2000L),
                new CouponSolution.AppliedCoupon(3L, 2000L)), solution.getAppliedCoupons());
    }

    @Test
    void capsDiscountAtTheAmountLeftAfterThePreviousCoupon() {
        CouponCandidate merchant = new CouponCandidate(4L, "MERCHANT_FIXED", 0L, 2000L, null);
        CouponCandidate platform = new CouponCandidate(5L, "PLATFORM_FIXED", 0L, 2000L, null);
        CouponSolution solution = solver.calculateCombination(3000L, Arrays.asList(merchant, platform));

        assertEquals(0L, solution.getOrderPayableCents());
        assertEquals(Arrays.asList(new CouponSolution.AppliedCoupon(4L, 2000L),
                new CouponSolution.AppliedCoupon(5L, 1000L)), solution.getAppliedCoupons());
    }
}
