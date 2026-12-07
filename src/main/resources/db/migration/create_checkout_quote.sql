CREATE TABLE IF NOT EXISTS tb_checkout_quote (
    quote_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    offer_id BIGINT UNSIGNED NOT NULL,
    quantity INT UNSIGNED NOT NULL,
    unit_price_cents BIGINT UNSIGNED NOT NULL,
    price_version INT UNSIGNED NOT NULL,
    original_amount_cents BIGINT UNSIGNED NOT NULL,
    order_payable_cents BIGINT UNSIGNED NOT NULL,
    total_cash_outlay_cents BIGINT UNSIGNED NOT NULL,
    coupon_breakdown JSON NOT NULL COMMENT '本次实际抵扣及逐券规则版本',
    created_at DATETIME NOT NULL COMMENT 'Asia/Shanghai',
    expires_at DATETIME NOT NULL COMMENT 'Asia/Shanghai',
    PRIMARY KEY (quote_id),
    CONSTRAINT ck_checkout_quote_quantity CHECK (quantity > 0),
    CONSTRAINT ck_checkout_quote_window CHECK (expires_at > created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
