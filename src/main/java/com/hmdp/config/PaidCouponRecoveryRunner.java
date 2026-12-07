package com.hmdp.config;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hmdp.entity.VoucherPaymentEvent;
import com.hmdp.event.VoucherPaymentConfirmedEvent;
import com.hmdp.mapper.VoucherPaymentEventMapper;
import com.hmdp.service.IPaidCouponFulfillmentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class PaidCouponRecoveryRunner implements ApplicationRunner {
    private final VoucherPaymentEventMapper paymentMapper;
    private final IPaidCouponFulfillmentService fulfillmentService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPaymentConfirmed(VoucherPaymentConfirmedEvent event) {
        tryFulfill(event.getOrderId());
    }

    @Override
    public void run(ApplicationArguments args) {
        long lastOrderId = 0;
        try {
            List<VoucherPaymentEvent> pending;
            do {
                pending = paymentMapper.selectList(new QueryWrapper<VoucherPaymentEvent>()
                        .select("order_id").isNull("fulfilled_at").gt("order_id", lastOrderId)
                        .orderByAsc("order_id").last("LIMIT 100"));
                for (VoucherPaymentEvent payment : pending) {
                    lastOrderId = payment.getOrderId();
                    tryFulfill(lastOrderId);
                }
            } while (!pending.isEmpty());
        } catch (DataAccessException exception) {
            log.error("启动时查询待到账的付费券失败", exception);
        }
    }

    private void tryFulfill(long orderId) {
        try {
            fulfillmentService.fulfill(orderId);
        } catch (RuntimeException exception) {
            log.error("付费券到账失败，保留支付事件待恢复，orderId={}", orderId, exception);
        }
    }
}
