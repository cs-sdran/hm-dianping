-- 在已创建两张套餐表、尚未录入套餐的本地学习库中执行一次。
START TRANSACTION;

INSERT INTO tb_group_offer
    (id, shop_id, title, price_cents, serves_people, status, price_version)
VALUES
    (101, 1, '【演示】三人聚餐套餐', 28000, 3, 1, 1),
    (102, 1, '【演示】双人旧套餐', 19800, 2, 0, 1),
    (103, 2, '【演示】双人烤肉套餐', 16800, 2, 1, 1);

INSERT INTO tb_group_offer_item (offer_id, item_name, quantity)
VALUES
    (101, '招牌烤鱼', 1),
    (101, '小吃拼盘', 1),
    (101, '饮料', 3),
    (102, '双人主食', 2),
    (102, '饮料', 2),
    (103, '烤肉拼盘', 1),
    (103, '米饭', 2);

COMMIT;

-- 验收应返回套餐 101 的三条商品明细。
SELECT
    o.id AS offer_id,
    o.title,
    o.price_cents,
    i.item_name,
    i.quantity
FROM tb_group_offer AS o
LEFT JOIN tb_group_offer_item AS i ON i.offer_id = o.id
WHERE o.shop_id = 1 AND o.status = 1
ORDER BY o.id, i.id;
