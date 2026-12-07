package com.hmdp.service.impl;

import com.hmdp.dto.Result;
import com.hmdp.dto.ReviewEvidence;
import com.hmdp.dto.ReviewReference;
import com.hmdp.mapper.ReviewEvidenceMapper;
import com.hmdp.service.IReviewEvidenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
@RequiredArgsConstructor
public class ReviewEvidenceServiceImpl implements IReviewEvidenceService {
    private static final int MAX_BATCH_SIZE = 200;
    private final ReviewEvidenceMapper mapper;

    @Override
    public Result findPage(Long shopId, ReviewEvidence.SourceType afterType, Long afterId,
                           int limit, boolean includeText) {
        if ((shopId != null && shopId <= 0) || limit <= 0 || limit > MAX_BATCH_SIZE) {
            return Result.fail("商家 ID 必须大于 0，每页可查询 1 到 " + MAX_BATCH_SIZE + " 条评价");
        }
        if ((afterType == null) != (afterId == null) || (afterId != null && afterId <= 0)) {
            return Result.fail("评价游标需要同时提供原文类型和大于 0 的 ID");
        }
        return Result.ok(mapper.findPage(shopId, afterType, afterId, limit, includeText));
    }

    @Override
    public Result verifyReferences(List<ReviewReference> references) {
        if (references == null || references.isEmpty() || references.size() > MAX_BATCH_SIZE) {
            return Result.fail("请提交 1 到 " + MAX_BATCH_SIZE + " 条待复核评价");
        }
        for (ReviewReference reference : references) {
            if (reference == null || reference.getShopId() == null || reference.getShopId() <= 0
                    || reference.getSourceType() == null || reference.getSourceId() == null || reference.getSourceId() <= 0) {
                return Result.fail("评价引用需要商家 ID、原文类型和原文 ID");
            }
        }
        return Result.ok(mapper.verifyReferences(references));
    }
}
