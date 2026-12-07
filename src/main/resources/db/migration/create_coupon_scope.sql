CREATE TABLE tb_coupon_scope (
    coupon_activity_id BIGINT UNSIGNED NOT NULL,
    offer_id BIGINT UNSIGNED NOT NULL,
    PRIMARY KEY (coupon_activity_id, offer_id),
    KEY idx_coupon_scope_offer (offer_id),
    CONSTRAINT fk_coupon_scope_activity
        FOREIGN KEY (coupon_activity_id) REFERENCES tb_coupon_activity (id),
    CONSTRAINT fk_coupon_scope_offer
        FOREIGN KEY (offer_id) REFERENCES tb_group_offer (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
