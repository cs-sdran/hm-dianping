CREATE TABLE tb_group_offer_item (
    id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    offer_id BIGINT UNSIGNED NOT NULL,
    item_name VARCHAR(128) NOT NULL,
    quantity SMALLINT UNSIGNED NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_group_offer_item_offer
        FOREIGN KEY (offer_id) REFERENCES tb_group_offer (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
