package com.hmdp.service;

import com.hmdp.dto.Result;

public interface IClaimBatchProcessor {

    Result processBatch(Long batchId);

    void recoverProcessingBatches();
}
