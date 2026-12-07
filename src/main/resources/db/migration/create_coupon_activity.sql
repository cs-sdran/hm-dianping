CREATE TABLE tb_coupon_activity (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    title VARCHAR(128) NOT NULL,
    discount_stage VARCHAR(32) NOT NULL COMMENT '优惠计算档位，如 MERCHANT_FIXED 或 PLATFORM_FIXED',
    min_spend_cents BIGINT UNSIGNED NOT NULL COMMENT '最低消费金额，单位为分',
    discount_cents BIGINT UNSIGNED NOT NULL COMMENT '固定抵扣金额，单位为分',
    stock INT UNSIGNED NOT NULL COMMENT '剩余可领数量',
    starts_at DATETIME NOT NULL COMMENT '活动开始时间，Asia/Shanghai',
    ends_at DATETIME NOT NULL COMMENT '活动结束时间，Asia/Shanghai',
    status TINYINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '1 上架，0 下架',
    rule_version INT UNSIGNED NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    CONSTRAINT ck_coupon_activity_window CHECK (ends_at > starts_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
