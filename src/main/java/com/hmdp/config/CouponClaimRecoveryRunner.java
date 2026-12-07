package com.hmdp.config;

import com.hmdp.service.IClaimBatchProcessor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class CouponClaimRecoveryRunner implements ApplicationRunner {

    private final IClaimBatchProcessor claimBatchProcessor;

    public CouponClaimRecoveryRunner(IClaimBatchProcessor claimBatchProcessor) {
        this.claimBatchProcessor = claimBatchProcessor;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            claimBatchProcessor.recoverProcessingBatches();
        } catch (DataAccessException exception) {
            log.error("启动时查询待恢复的领券批次失败", exception);
        }
    }
}
