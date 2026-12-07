package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.dto.ClaimBatchRequest;
import com.hmdp.dto.Result;
import com.hmdp.entity.CouponClaimBatch;

public interface ICouponClaimBatchService extends IService<CouponClaimBatch> {

    Result submitBatch(ClaimBatchRequest request, Long userId);

    Result getBatch(Long batchId, Long userId);
}
