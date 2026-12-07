-- 智能找店按候选商家批量读取在售套餐。
ALTER TABLE tb_group_offer
    ADD INDEX idx_group_offer_shop_status (shop_id, status);
