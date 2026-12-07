ALTER TABLE tb_voucher_order
    ADD COLUMN payable_amount_cents BIGINT UNSIGNED NULL
        COMMENT '下单时购券金额（分），NULL 表示旧订单没有价格快照';

ALTER TABLE tb_coupon_activity
    ADD COLUMN seckill_voucher_id BIGINT UNSIGNED NULL COMMENT '关联原秒杀券，NULL 表示免费活动',
    ADD UNIQUE KEY uk_coupon_activity_seckill_voucher (seckill_voucher_id),
    ADD CONSTRAINT fk_coupon_activity_seckill_voucher
        FOREIGN KEY (seckill_voucher_id) REFERENCES tb_seckill_voucher (voucher_id),
    ADD CONSTRAINT ck_coupon_activity_paid_stage
        CHECK (seckill_voucher_id IS NULL OR discount_stage = 'VOUCHER_FIXED');

CREATE TABLE tb_voucher_payment_event (
    order_id BIGINT NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    coupon_activity_id BIGINT UNSIGNED NOT NULL,
    payment_reference VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    amount_cents BIGINT NOT NULL,
    paid_at DATETIME NOT NULL,
    user_coupon_id BIGINT UNSIGNED NULL,
    fulfilled_at DATETIME NULL,
    PRIMARY KEY (order_id),
    UNIQUE KEY uk_voucher_payment_reference (payment_reference),
    KEY idx_voucher_payment_pending (fulfilled_at, order_id),
    CONSTRAINT ck_voucher_payment_positive CHECK (amount_cents > 0),
    CONSTRAINT fk_voucher_payment_order FOREIGN KEY (order_id) REFERENCES tb_voucher_order (id),
    CONSTRAINT fk_voucher_payment_activity FOREIGN KEY (coupon_activity_id) REFERENCES tb_coupon_activity (id),
    CONSTRAINT fk_voucher_payment_wallet FOREIGN KEY (user_coupon_id) REFERENCES tb_user_coupon (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE tb_user_coupon
    ADD UNIQUE KEY uk_user_coupon_source_activity (source_type, source_id, coupon_activity_id);
