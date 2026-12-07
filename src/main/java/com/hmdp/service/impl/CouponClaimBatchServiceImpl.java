package com.hmdp.service.impl;

import cn.hutool.crypto.digest.DigestUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.ClaimBatchRequest;
import com.hmdp.dto.ClaimBatchResponse;
import com.hmdp.dto.ClaimItemResult;
import com.hmdp.dto.Result;
import com.hmdp.dto.VoucherBreakdown;
import com.hmdp.entity.CheckoutQuote;
import com.hmdp.entity.CouponClaimBatch;
import com.hmdp.entity.CouponClaimItem;
import com.hmdp.event.CouponClaimBatchCreatedEvent;
import com.hmdp.mapper.CheckoutQuoteMapper;
import com.hmdp.mapper.CouponClaimBatchMapper;
import com.hmdp.mapper.CouponClaimItemMapper;
import com.hmdp.service.ICouponClaimBatchService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class CouponClaimBatchServiceImpl extends ServiceImpl<CouponClaimBatchMapper, CouponClaimBatch>
        implements ICouponClaimBatchService {

    @Resource
    private CheckoutQuoteMapper checkoutQuoteMapper;

    @Resource
    private CouponClaimItemMapper couponClaimItemMapper;

    @Resource
    private Clock businessClock;

    @Resource
    private ApplicationEventPublisher eventPublisher;

    @Override
    @Transactional
    public Result submitBatch(ClaimBatchRequest request, Long userId) {
        if (userId == null || userId <= 0) {
            return Result.fail("请先登录");
        }
        if (request == null) {
            return Result.fail("请求不能为空");
        }

        String quoteId = request.getQuoteId();
        if (quoteId == null || quoteId.trim().isEmpty()) {
            return Result.fail("报价 ID 不能为空");
        }
        quoteId = quoteId.trim();
        String requestId = request.getRequestId();
        if (requestId == null || requestId.trim().isEmpty() || requestId.length() > 64
                || !StandardCharsets.US_ASCII.newEncoder().canEncode(requestId)) {
            return Result.fail("请求 ID 必须是 1 到 64 位 ASCII 字符");
        }
        List<Long> couponIds = request.getCouponIds();
        if (couponIds == null || couponIds.isEmpty()
                || couponIds.stream().anyMatch(id -> id == null || id <= 0)) {
            return Result.fail("请选择有效的优惠券");
        }
        if (new HashSet<>(couponIds).size() != couponIds.size()) {
            return Result.fail("优惠券不能重复选择");
        }

        // 券 ID 的顺序不影响摘要，重试时先用摘要核对原批次。
        List<Long> sortedCouponIds = new ArrayList<>(couponIds);
        Collections.sort(sortedCouponIds);
        String requestContent = JSONUtil.toJsonStr(Arrays.asList(quoteId, sortedCouponIds));
        String requestHash = DigestUtil.sha256Hex(requestContent);
        CouponClaimBatch existing = findByRequestKey(userId, requestId, false);
        if (existing != null) {
            return replayBatch(existing, requestHash, false);
        }

        CheckoutQuote quote = checkoutQuoteMapper.selectById(quoteId);
        if (quote == null) {
            return Result.fail("报价不存在");
        }
        if (!userId.equals(quote.getUserId())) {
            return Result.fail("当前报价不属于该用户");
        }
        LocalDateTime now = LocalDateTime.now(businessClock).withNano(0);
        if (!now.isBefore(quote.getExpiresAt())) {
            return Result.fail("报价已过期，请重新试算");
        }

        List<VoucherBreakdown> voucherBreakdowns = JSONUtil.toList(
                JSONUtil.parseArray(quote.getCouponBreakdown()), VoucherBreakdown.class);
        Set<Long> claimableIds = new HashSet<>();
        for (VoucherBreakdown item : voucherBreakdowns) {
            if (Boolean.TRUE.equals(item.getRequiresClaim())) {
                claimableIds.add(item.getCouponId());
            }
        }

        if (!claimableIds.containsAll(couponIds)) {
            return Result.fail("所选优惠券不在这份报价的可领取明细中");
        }
        CouponClaimBatch couponClaimBatch = new CouponClaimBatch();
        couponClaimBatch.setQuoteId(quote.getQuoteId());
        couponClaimBatch.setRequestId(requestId);
        couponClaimBatch.setRequestHash(requestHash);
        couponClaimBatch.setUserId(userId);
        couponClaimBatch.setStatus("processing");
        couponClaimBatch.setCreatedAt(now);
        couponClaimBatch.setUpdatedAt(now);
        try {
            if (!save(couponClaimBatch)) {
                throw new IllegalStateException("创建领券批次失败");
            }
        } catch (DuplicateKeyException duplicate) {
            // 并发插入撞上唯一键时，用共享锁读刚提交的批次，避开事务的旧快照。
            CouponClaimBatch concurrentBatch = findByRequestKey(userId, requestId, true);
            if (concurrentBatch == null) {
                throw duplicate;
            }
            return replayBatch(concurrentBatch, requestHash, true);
        }

        List<CouponClaimItem> items = new ArrayList<>();
        for (Long couponId : couponIds) {
            CouponClaimItem couponClaimItem = new CouponClaimItem();
            couponClaimItem.setBatchId(couponClaimBatch.getId());
            couponClaimItem.setCouponActivityId(couponId);
            couponClaimItem.setStatus("pending");
            couponClaimItem.setCreatedAt(now);
            couponClaimItem.setUpdatedAt(now);
            if (couponClaimItemMapper.insert(couponClaimItem) != 1) {
                throw new IllegalStateException("创建领券明细失败");
            }

            items.add(couponClaimItem);
        }

        eventPublisher.publishEvent(new CouponClaimBatchCreatedEvent(couponClaimBatch.getId()));
        return Result.ok(toResponse(couponClaimBatch, items));
    }

    @Override
    @Transactional(readOnly = true)
    public Result getBatch(Long batchId, Long userId) {
        if (userId == null || userId <= 0) {
            return Result.fail("请先登录");
        }
        if (batchId == null || batchId <= 0) {
            return Result.fail("批次不存在");
        }
        CouponClaimBatch batch = baseMapper.selectOne(new QueryWrapper<CouponClaimBatch>()
                .eq("id", batchId)
                .eq("user_id", userId));
        if (batch == null) {
            return Result.fail("批次不存在");
        }
        return Result.ok(readBatchResponse(batch, false));
    }

    private CouponClaimBatch findByRequestKey(Long userId, String requestId, boolean currentRead) {
        QueryWrapper<CouponClaimBatch> query = new QueryWrapper<CouponClaimBatch>()
                .eq("user_id", userId)
                .eq("request_id", requestId);
        if (currentRead) {
            query.last("FOR SHARE");
        }
        return baseMapper.selectOne(query);
    }

    private Result replayBatch(CouponClaimBatch batch, String requestHash, boolean currentRead) {
        if (!requestHash.equals(batch.getRequestHash())) {
            return Result.fail("请求 ID 已用于不同的报价或优惠券");
        }
        return Result.ok(readBatchResponse(batch, currentRead));
    }

    private ClaimBatchResponse readBatchResponse(CouponClaimBatch batch, boolean currentRead) {
        QueryWrapper<CouponClaimItem> query = new QueryWrapper<CouponClaimItem>()
                .eq("batch_id", batch.getId())
                .orderByAsc("id");
        if (currentRead) {
            query.last("FOR SHARE");
        }
        return toResponse(batch, couponClaimItemMapper.selectList(query));
    }

    private ClaimBatchResponse toResponse(CouponClaimBatch batch, List<CouponClaimItem> items) {
        List<ClaimItemResult> results = new ArrayList<>();
        for (CouponClaimItem saved : items) {
            ClaimItemResult item = new ClaimItemResult();
            item.setClaimItemId(saved.getId());
            item.setCouponId(saved.getCouponActivityId());
            item.setStatus(saved.getStatus());
            item.setUserCouponId(saved.getUserCouponId());
            item.setFailureCode(saved.getFailureCode());
            results.add(item);
        }
        ClaimBatchResponse response = new ClaimBatchResponse();
        response.setBatchId(batch.getId());
        response.setStatus(batch.getStatus());
        response.setItems(results);
        return response;
    }
}
