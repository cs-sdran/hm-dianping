ALTER TABLE tb_coupon_activity
    ADD COLUMN discount_rate_bps SMALLINT UNSIGNED NULL
        COMMENT '按比例减免的基点数，1000 表示减免 10%',
    ADD CONSTRAINT ck_coupon_activity_discount_rate
        CHECK (discount_rate_bps IS NULL OR discount_rate_bps BETWEEN 1 AND 10000);
