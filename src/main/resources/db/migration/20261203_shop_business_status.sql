CREATE TABLE tb_shop_business_status (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    shop_id BIGINT UNSIGNED NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    starts_at DATETIME NOT NULL COMMENT '状态生效开始，北京时间，含开始时刻',
    ends_at DATETIME NOT NULL COMMENT '状态生效结束，北京时间，不含结束时刻',
    confirmed_at DATETIME NOT NULL COMMENT '商家实际确认时刻，北京时间',
    reason VARCHAR(255) NULL COMMENT '可向用户显示的状态说明',
    PRIMARY KEY (id),
    KEY idx_shop_business_status_window (shop_id, ends_at, starts_at),
    CONSTRAINT fk_shop_business_status_shop FOREIGN KEY (shop_id) REFERENCES tb_shop (id),
    CONSTRAINT ck_shop_business_status_type CHECK (status IN ('OPEN', 'TEMPORARILY_CLOSED')),
    CONSTRAINT ck_shop_business_status_window CHECK (ends_at > starts_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
