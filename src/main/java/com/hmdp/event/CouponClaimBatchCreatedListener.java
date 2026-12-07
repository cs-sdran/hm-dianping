package com.hmdp.event;

import com.hmdp.dto.Result;
import com.hmdp.service.IClaimBatchProcessor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
public class CouponClaimBatchCreatedListener {

    private final IClaimBatchProcessor claimBatchProcessor;
    private final TaskExecutor taskExecutor;

    public CouponClaimBatchCreatedListener(IClaimBatchProcessor claimBatchProcessor,
                                           @Qualifier("applicationTaskExecutor") TaskExecutor taskExecutor) {
        this.claimBatchProcessor = claimBatchProcessor;
        this.taskExecutor = taskExecutor;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onBatchCreated(CouponClaimBatchCreatedEvent event) {
        Long batchId = event.getBatchId();
        log.info("领券批次已提交，batchId={}", batchId);

        // 在后台线程执行，各张券通过原有的单券事务处理。
        try {
            taskExecutor.execute(() -> processBatch(batchId));
        } catch (TaskRejectedException exception) {
            log.warn("后台执行器未接收领券任务，批次留待恢复，batchId={}", batchId, exception);
        }
    }

    private void processBatch(Long batchId) {
        try {
            Result result = claimBatchProcessor.processBatch(batchId);
            if (!Boolean.TRUE.equals(result.getSuccess())) {
                log.warn("后台领券处理失败，batchId={}，原因={}", batchId, result.getErrorMsg());
            }
        } catch (RuntimeException exception) {
            log.error("后台领券处理异常，批次留待恢复，batchId={}", batchId, exception);
        }
    }
}
