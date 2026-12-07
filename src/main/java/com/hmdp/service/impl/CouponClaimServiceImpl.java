package com.hmdp.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.entity.CouponActivity;
import com.hmdp.entity.CouponClaimBatch;
import com.hmdp.entity.CouponClaimItem;
import com.hmdp.entity.UserCoupon;
import com.hmdp.mapper.CouponActivityMapper;
import com.hmdp.mapper.CouponClaimBatchMapper;
import com.hmdp.mapper.CouponClaimItemMapper;
import com.hmdp.mapper.UserCouponMapper;
import com.hmdp.service.ICouponClaimService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import javax.annotation.Resource;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CouponClaimServiceImpl extends ServiceImpl<UserCouponMapper, UserCoupon>
        implements ICouponClaimService {

    @Resource
    private CouponActivityMapper couponActivityMapper;

    @Resource
    private Clock businessClock;

    @Resource
    private CouponClaimItemMapper claimItemMapper;

    @Resource
    private CouponClaimBatchMapper claimBatchMapper;

    @Override
    @Transactional
    public Result claimOne(long userId, long couponActivityId, long claimItemId) {
        if (userId <= 0 || couponActivityId <= 0 || claimItemId <= 0) {
            return Result.fail("用户、券活动和领取明细 ID 必须大于零");
        }
        // 同一条明细由先拿到行锁的事务处理，后续请求可以读到已提交的结果。
        CouponClaimItem item = claimItemMapper.selectOne(new QueryWrapper<CouponClaimItem>()
                .eq("id", claimItemId)
                .last("FOR UPDATE"));
        if (item == null || item.getCouponActivityId() != couponActivityId) {
            return Result.fail("领取明细不存在或与券活动不匹配");
        }
        CouponClaimBatch batch = claimBatchMapper.selectById(item.getBatchId());
        if (batch == null || batch.getUserId() != userId) {
            return Result.fail("领取明细不属于该用户");
        }
        if ("succeeded".equals(item.getStatus())) {
            return Result.ok(item.getUserCouponId());
        }
        if (!"pending".equals(item.getStatus())) {
            return Result.fail("领取明细已处理");
        }

        LocalDateTime now = LocalDateTime.now(businessClock).truncatedTo(ChronoUnit.SECONDS);
        // 由同一条 UPDATE 核验启用状态、有效期和库存，并扣减一张。
        int updated = couponActivityMapper.decreaseStockIfAvailable(couponActivityId, now);
        if (updated != 1) {
            String failureCode = unavailableReason(couponActivityId, now);
            int recorded = claimItemMapper.update(null, new UpdateWrapper<CouponClaimItem>()
                    .eq("id", claimItemId)
                    .eq("status", "pending")
                    .set("status", "failed")
                    .set("failure_code", failureCode)
                    .set("updated_at", now));
            if (recorded != 1) {
                throw new IllegalStateException("写入领取失败结果失败");
            }
            return Result.fail("优惠券当前不可领取或库存不足");
        }

        UserCoupon userCoupon = new UserCoupon();
        userCoupon.setUserId(userId);
        userCoupon.setCouponActivityId(couponActivityId);
        userCoupon.setStatus("AVAILABLE");
        userCoupon.setSourceType("claim_item");
        userCoupon.setSourceId(claimItemId);
        userCoupon.setCreatedAt(now);

        if (!save(userCoupon)) {
            throw new IllegalStateException("发券入包失败");
        }

        // 与扣库存、发券入包一起提交，任一步失败会回滚整张券的处理。
        int recorded = claimItemMapper.update(null, new UpdateWrapper<CouponClaimItem>()
                .eq("id", claimItemId)
                .eq("status", "pending")
                .set("status", "succeeded")
                .set("user_coupon_id", userCoupon.getId())
                .set("updated_at", now));
        if (recorded != 1) {
            throw new IllegalStateException("写入领取结果失败");
        }

        return Result.ok(userCoupon.getId());
    }

    private String unavailableReason(long couponActivityId, LocalDateTime now) {
        // 使用加锁读，按扣库存失败后的当前记录确认是否售罄。
        CouponActivity activity = couponActivityMapper.selectOne(new QueryWrapper<CouponActivity>()
                .eq("id", couponActivityId)
                .last("FOR UPDATE"));
        if (activity != null && activity.getSeckillVoucherId() == null && Integer.valueOf(0).equals(activity.getStock())
                && Integer.valueOf(1).equals(activity.getStatus())
                && !now.isBefore(activity.getStartsAt()) && !now.isAfter(activity.getEndsAt())) {
            return "COUPON_SOLD_OUT";
        }
        return "COUPON_UNAVAILABLE";
    }
}
