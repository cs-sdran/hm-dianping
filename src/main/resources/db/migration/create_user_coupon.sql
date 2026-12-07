CREATE TABLE IF NOT EXISTS tb_user_coupon (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id BIGINT UNSIGNED NOT NULL,
    coupon_activity_id BIGINT UNSIGNED NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'AVAILABLE'
        COMMENT 'AVAILABLE=已到账可用，USED=已使用',
    source_type VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
        COMMENT 'claim_item=免费领取明细，seckill_order=秒杀订单',
    source_id BIGINT NOT NULL COMMENT '根据 source_type 指向领取明细 ID 或秒杀订单 ID',
    created_at DATETIME NOT NULL COMMENT '入包时间，Asia/Shanghai',
    PRIMARY KEY (id),
    -- 首版同一用户对同一活动只能入包一次，使用后也保留原记录。
    UNIQUE KEY uk_user_coupon_user_activity (user_id, coupon_activity_id),
    KEY idx_user_coupon_activity (coupon_activity_id),
    CONSTRAINT fk_user_coupon_user
        FOREIGN KEY (user_id) REFERENCES tb_user (id),
    CONSTRAINT fk_user_coupon_activity
        FOREIGN KEY (coupon_activity_id) REFERENCES tb_coupon_activity (id),
    CONSTRAINT ck_user_coupon_status CHECK (status IN ('AVAILABLE', 'USED')),
    CONSTRAINT ck_user_coupon_source CHECK (source_type IN ('claim_item', 'seckill_order'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
