package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Value;

import java.time.LocalDateTime;

@Value
public class VoucherPaymentReceipt {
    @JsonProperty("order_id")
    String orderId;

    @JsonProperty("payment_reference")
    String paymentReference;

    @JsonProperty("paid_amount_cents")
    long paidAmountCents;

    @JsonProperty("paid_at")
    LocalDateTime paidAt;
}
