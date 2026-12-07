-- 先建券活动表和适用范围表，并导入套餐 101。
-- 券活动 1 和 2 用于本地演示。
START TRANSACTION;

INSERT INTO tb_coupon_activity
    (id, title, discount_stage, min_spend_cents, discount_cents, stock,
     starts_at, ends_at, status, rule_version)
VALUES
    (1, '【演示】商家满200减10', 'MERCHANT_FIXED', 20000, 1000, 5,
     '2026-01-01 00:00:00', '2028-01-01 00:00:00', 1, 1),
    (2, '【演示】平台满250减20', 'PLATFORM_FIXED', 25000, 2000, 1,
     '2026-01-01 00:00:00', '2028-01-01 00:00:00', 1, 1);

INSERT INTO tb_coupon_scope (coupon_activity_id, offer_id)
VALUES (1, 101), (2, 101);

COMMIT;

-- 验收应查到套餐 101 当前关联的两条券活动记录。
SELECT
    s.offer_id,
    a.id AS coupon_activity_id,
    a.title,
    a.discount_stage,
    a.min_spend_cents,
    a.discount_cents,
    a.stock,
    a.starts_at,
    a.ends_at,
    a.status,
    a.rule_version
FROM tb_coupon_scope AS s
JOIN tb_coupon_activity AS a ON a.id = s.coupon_activity_id
WHERE s.offer_id = 101
ORDER BY a.id;

-- 在本地演示库模拟确认前平台券售罄时，单独执行下面一行。
-- UPDATE tb_coupon_activity SET stock = 0 WHERE id = 2;
