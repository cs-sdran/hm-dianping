package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.hmdp.dto.Result;
import com.hmdp.entity.CouponClaimBatch;
import com.hmdp.entity.CouponClaimItem;
import com.hmdp.entity.UserCoupon;
import com.hmdp.mapper.CouponClaimBatchMapper;
import com.hmdp.mapper.CouponClaimItemMapper;
import com.hmdp.service.IClaimBatchProcessor;
import com.hmdp.service.ICouponClaimService;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

import javax.annotation.Resource;

import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class ClaimBatchProcessorImpl implements IClaimBatchProcessor {

    private final MessageConverter rabbitMessageConverter;

    @Resource
    private CouponClaimBatchMapper couponClaimBatchMapper;

    @Resource
    private CouponClaimItemMapper claimItemMapper;

    @Resource
    private ICouponClaimService couponClaimService;

    @Resource
    private Clock businessClock;

    ClaimBatchProcessorImpl(MessageConverter rabbitMessageConverter) {
      this.rabbitMessageConverter = rabbitMessageConverter;
    }

    @Override
    public void recoverProcessingBatches() {
        List<CouponClaimBatch> processingBatches = couponClaimBatchMapper.selectList(new QueryWrapper<CouponClaimBatch>()
                .eq("status", "processing")
                .orderByAsc("id"));
        log.info("找到待恢复的领券批次，数量={}", processingBatches.size());

        for (CouponClaimBatch batch : processingBatches) {
            Long batchId = batch.getId();
            try {
                Result result = processBatch(batchId);
                if (!Boolean.TRUE.equals(result.getSuccess())) {
                    log.warn("领券批次恢复失败，batchId={}，原因={}", batchId, result.getErrorMsg());
                }
            } catch (RuntimeException exception) {
                log.error("领券批次恢复异常，继续处理后续批次，batchId={}", batchId, exception);
            }
        }
    }

    @Override
    public Result processBatch(Long batchId) {
        if (batchId == null || batchId <= 0) {
            return Result.fail("批次不存在");
        }
        CouponClaimBatch batch = couponClaimBatchMapper.selectById(batchId);
        if (batch == null) {
            return Result.fail("批次不存在");
        }
        List<CouponClaimItem> pendingItems = claimItemMapper.selectList(new QueryWrapper<CouponClaimItem>()
                .eq("batch_id", batchId)
                .eq("status", "pending")
                .orderByAsc("id"));

        // 逐张调用 Spring 事务入口，已提交的上一张券可以独立保留。
        for (CouponClaimItem item : pendingItems) {
            try {
                processItem(batch.getUserId(), item);
            } catch (TransientDataAccessException | RecoverableDataAccessException exception) {
                // 单券事务已经回滚，这条明细仍可在下一轮处理。
                log.warn("领券明细暂缓处理，batchId={}, itemId={}", batchId, item.getId(), exception);
            }
        }

        // 按数据库里最新的明细状态统计处理结果。
        List<CouponClaimItem> couponClaimItems = claimItemMapper.selectList(new QueryWrapper<CouponClaimItem>()
                .eq("batch_id", batchId));
        int pendingCount = 0;
        int succeededCount = 0;
        int failedCount = 0;

        for (CouponClaimItem item : couponClaimItems) {
            String status = item.getStatus();
            if ("pending".equals(status)) {
                pendingCount++;
            } else if ("succeeded".equals(status)) {
                succeededCount++;
            } else if ("failed".equals(status)) {
                failedCount++;
            }
        }

        if (pendingCount > 0) {
            return Result.ok(batchId);
        }
        if (couponClaimItems.isEmpty() || succeededCount + failedCount != couponClaimItems.size()) {
            return Result.fail("领取明细状态异常");
        }

        String batchStatus;
        if (failedCount == 0) {
            batchStatus = "completed";
        } else if (succeededCount == 0) {
            batchStatus = "failed";
        } else {
            batchStatus = "partial";
        }

        // 只结束仍在处理中的批次，重复处理时保留已经写入的结果。
        couponClaimBatchMapper.update(null, new UpdateWrapper<CouponClaimBatch>()
                .eq("id", batchId)
                .eq("status", "processing")
                .set("status", batchStatus)
                .set("updated_at", LocalDateTime.now(businessClock).withNano(0)));

        return Result.ok(batchId);
    }

    private void processItem(Long userId, CouponClaimItem item) {
        try {
            couponClaimService.claimOne(userId, item.getCouponActivityId(), item.getId());
        } catch (DuplicateKeyException exception) {
            // 扣库存已回滚。确认券包里有同一活动的券，再记录重复领取。
            int held = couponClaimService.count(new QueryWrapper<UserCoupon>()
                    .eq("user_id", userId)
                    .eq("coupon_activity_id", item.getCouponActivityId()));
            if (held == 0) {
                throw exception;
            }
            claimItemMapper.update(null, new UpdateWrapper<CouponClaimItem>()
                    .eq("id", item.getId())
                    .eq("status", "pending")
                    .set("status", "failed")
                    .set("failure_code", "COUPON_ALREADY_CLAIMED")
                    .set("updated_at", LocalDateTime.now(businessClock).withNano(0)));
        }
    }
}
