CREATE TABLE IF NOT EXISTS tb_coupon_claim_batch (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id BIGINT UNSIGNED NOT NULL,
    quote_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'processing',
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_claim_batch_user_request (user_id, request_id),
    KEY idx_claim_batch_quote (quote_id),
    CONSTRAINT fk_claim_batch_quote FOREIGN KEY (quote_id) REFERENCES tb_checkout_quote (quote_id),
    CONSTRAINT fk_claim_batch_user FOREIGN KEY (user_id) REFERENCES tb_user (id),
    CONSTRAINT ck_claim_batch_status CHECK (status IN ('processing', 'completed', 'partial', 'failed'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS tb_coupon_claim_item (
    id BIGINT NOT NULL AUTO_INCREMENT,
    batch_id BIGINT UNSIGNED NOT NULL,
    coupon_activity_id BIGINT UNSIGNED NOT NULL,
    status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'pending',
    user_coupon_id BIGINT UNSIGNED DEFAULT NULL,
    failure_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_claim_item_batch_activity (batch_id, coupon_activity_id),
    KEY idx_claim_item_activity (coupon_activity_id),
    KEY idx_claim_item_user_coupon (user_coupon_id),
    CONSTRAINT fk_claim_item_activity FOREIGN KEY (coupon_activity_id) REFERENCES tb_coupon_activity (id),
    CONSTRAINT fk_claim_item_batch FOREIGN KEY (batch_id) REFERENCES tb_coupon_claim_batch (id),
    CONSTRAINT fk_claim_item_user_coupon FOREIGN KEY (user_coupon_id) REFERENCES tb_user_coupon (id),
    CONSTRAINT ck_claim_item_status CHECK (status IN ('pending', 'succeeded', 'failed'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
