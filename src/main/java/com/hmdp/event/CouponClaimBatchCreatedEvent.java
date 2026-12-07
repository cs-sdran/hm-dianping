package com.hmdp.event;

public final class CouponClaimBatchCreatedEvent {

    private final Long batchId;

    public CouponClaimBatchCreatedEvent(Long batchId) {
        this.batchId = batchId;
    }

    public Long getBatchId() {
        return batchId;
    }
}
