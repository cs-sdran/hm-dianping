-- 在黑马点评本地开发库中执行。先在客户端选中项目使用的库，并确认套餐、券活动和评价证据迁移已执行。
-- 所有新增商家、套餐、优惠券和评价均为模拟数据。模拟评价没有关联核销订单。
-- 可重复执行。相同演示记录会跳过，已消耗的领券库存不会补回。请在同一个连接中执行完整文件。
-- 如果执行遇到错误，请停止并执行 ROLLBACK，再检查缺少的表或迁移。
SET NAMES utf8mb4;

DROP TEMPORARY TABLE IF EXISTS demo_assistant_shops, demo_assistant_offers,
    demo_assistant_coupons, demo_assistant_reviews;

CREATE TEMPORARY TABLE demo_assistant_shops (
    shop_key VARCHAR(24) PRIMARY KEY,
    shop_name VARCHAR(128) NOT NULL,
    type_id BIGINT UNSIGNED,
    address VARCHAR(255),
    x DOUBLE,
    y DOUBLE,
    avg_price INT,
    open_hours VARCHAR(32),
    shop_id BIGINT UNSIGNED
) DEFAULT CHARSET = utf8mb4;

CREATE TEMPORARY TABLE demo_assistant_offers (
    shop_key VARCHAR(24) PRIMARY KEY,
    title VARCHAR(128) NOT NULL,
    price_cents BIGINT UNSIGNED NOT NULL,
    serves_people SMALLINT UNSIGNED NOT NULL,
    main_item VARCHAR(128) NOT NULL,
    extra_item VARCHAR(128) NOT NULL,
    offer_id BIGINT UNSIGNED
) DEFAULT CHARSET = utf8mb4;

CREATE TEMPORARY TABLE demo_assistant_coupons (
    shop_key VARCHAR(24) NOT NULL,
    title VARCHAR(128) PRIMARY KEY,
    discount_stage VARCHAR(32) NOT NULL,
    min_spend_cents BIGINT UNSIGNED NOT NULL,
    discount_cents BIGINT UNSIGNED NOT NULL,
    stock INT UNSIGNED NOT NULL,
    starts_at DATETIME NOT NULL,
    ends_at DATETIME NOT NULL,
    activity_id BIGINT UNSIGNED
) DEFAULT CHARSET = utf8mb4;

CREATE TEMPORARY TABLE demo_assistant_reviews (
    shop_key VARCHAR(24) PRIMARY KEY,
    note_text VARCHAR(500) NOT NULL,
    comment_1 VARCHAR(240) NOT NULL,
    comment_2 VARCHAR(240) NOT NULL,
    comment_3 VARCHAR(240) NOT NULL,
    blog_id BIGINT UNSIGNED
) DEFAULT CHARSET = utf8mb4;

START TRANSACTION;

-- 1. 新增三家美食、两家 KTV。坐标在智能找店页面默认杭州示例位置附近。
-- 最后五行只用来定位原库中的商家，如果没有对应门店则跳过。
INSERT INTO demo_assistant_shops (shop_key, shop_name, type_id, address, x, y, avg_price, open_hours)
VALUES
    ('noodle', '【演示】运河小面馆', 1, '拱墅区运河上街演示铺位 A01', 120.150560, 30.333920, 24, '09:00-21:30'),
    ('tea', '【演示】桥西茶餐厅', 1, '拱墅区运河上街演示铺位 A02', 120.147960, 30.335210, 52, '10:00-22:00'),
    ('hotpot', '【演示】拱宸桥砂锅小馆', 1, '拱墅区运河上街演示铺位 A03', 120.147280, 30.330710, 75, '11:00-23:00'),
    ('ktv_river', '【演示】运河回声KTV', 2, '拱墅区运河上街演示铺位 B01', 120.149710, 30.333790, 59, '12:00-02:00'),
    ('ktv_star', '【演示】北岸星光KTV', 2, '拱墅区运河上街演示铺位 B02', 120.152560, 30.336240, 85, '13:00-01:00'),
    ('bbq', '蔡馬洪涛烤肉·老北京铜锅涮羊肉', NULL, NULL, NULL, NULL, NULL, NULL),
    ('lamb', '羊老三羊蝎子牛仔排北派炭火锅(运河上街店)', NULL, NULL, NULL, NULL, NULL, NULL),
    ('sushi', '浅草屋寿司（运河上街店）', NULL, NULL, NULL, NULL, NULL, NULL),
    ('deer', '新白鹿餐厅(运河上街店)', NULL, NULL, NULL, NULL, NULL, NULL),
    ('ktv_original', '开乐迪KTV（运河上街店）', NULL, NULL, NULL, NULL, NULL, NULL);

INSERT INTO tb_shop (name, type_id, images, area, address, x, y, avg_price, sold, comments, score, open_hours)
SELECT seed.shop_name, seed.type_id, CONCAT('/imgs', category.icon), '运河上街',
       seed.address, seed.x, seed.y, seed.avg_price, 0, 3, 44, seed.open_hours
FROM demo_assistant_shops seed
JOIN tb_shop_type category ON category.id = seed.type_id
WHERE NOT EXISTS (SELECT 1 FROM tb_shop existing WHERE BINARY existing.name = BINARY seed.shop_name);

UPDATE demo_assistant_shops seed
SET shop_id = (SELECT MIN(shop.id) FROM tb_shop shop WHERE BINARY shop.name = BINARY seed.shop_name);

-- 2. 套餐金额以分存储。每个套餐加两条内容明细。
INSERT INTO demo_assistant_offers (shop_key, title, price_cents, serves_people, main_item, extra_item)
VALUES
    ('noodle', '【演示】运河小面双人套餐', 4200, 2, '双人招牌面组合', '凉菜'),
    ('tea', '【演示】桥西茶餐厅双人套餐', 9800, 2, '双人叉烧饭组合', '港式奶茶拼杯'),
    ('hotpot', '【演示】拱宸桥砂锅双人套餐', 13800, 2, '砂锅双人份', '时蔬拼盘'),
    ('ktv_river', '【演示】运河回声双人小包', 9900, 2, '小包厢两小时', '饮料拼盘'),
    ('ktv_star', '【演示】北岸星光双人小包', 15800, 2, '小包厢两小时', '果盘'),
    ('bbq', '【演示】蔡馬双人铜锅套餐', 15800, 2, '双人涮羊肉组合', '蔬菜拼盘'),
    ('lamb', '【演示】羊老三双人羊蝎子套餐', 18800, 2, '羊蝎子锅', '手擀面'),
    ('sushi', '【演示】浅草屋双人寿司套餐', 14800, 2, '双人握寿司拼盘', '味噌汤组合'),
    ('deer', '【演示】新白鹿双人杭帮菜套餐', 11800, 2, '杭帮菜两道', '时蔬'),
    ('ktv_original', '【演示】开乐迪双人欢唱套餐', 12800, 2, '小包厢两小时', '饮料拼盘');

INSERT INTO tb_group_offer (shop_id, title, price_cents, serves_people, status, price_version)
SELECT shop.shop_id, seed.title, seed.price_cents, seed.serves_people, 1, 1
FROM demo_assistant_offers seed
JOIN demo_assistant_shops shop ON shop.shop_key = seed.shop_key AND shop.shop_id IS NOT NULL
WHERE NOT EXISTS (
    SELECT 1 FROM tb_group_offer existing
    WHERE existing.shop_id = shop.shop_id AND BINARY existing.title = BINARY seed.title
);

UPDATE demo_assistant_offers seed
JOIN demo_assistant_shops shop ON shop.shop_key = seed.shop_key
SET seed.offer_id = (
    SELECT MIN(offer.id) FROM tb_group_offer offer
    WHERE offer.shop_id = shop.shop_id AND BINARY offer.title = BINARY seed.title
);

INSERT INTO tb_group_offer_item (offer_id, item_name, quantity)
SELECT item.offer_id, item.item_name, 1
FROM (
    SELECT seed.offer_id, CASE slot.line_no WHEN 1 THEN seed.main_item ELSE seed.extra_item END AS item_name
    FROM demo_assistant_offers seed
    CROSS JOIN (SELECT 1 AS line_no UNION ALL SELECT 2) slot
    WHERE seed.offer_id IS NOT NULL
) item
WHERE NOT EXISTS (
    SELECT 1 FROM tb_group_offer_item existing
    WHERE existing.offer_id = item.offer_id AND BINARY existing.item_name = BINARY item.item_name
);

-- 3. 免费领券活动使用 tb_coupon_scope 关联套餐。时间按北京时间存储。
-- 正常券从导入前一天起有效一年。另有售罄、已过期、未开始三种演示状态。
SET @assistant_demo_today = DATE(CONVERT_TZ(UTC_TIMESTAMP(), '+00:00', '+08:00'));
SET @assistant_demo_start = @assistant_demo_today - INTERVAL 1 DAY;
SET @assistant_demo_end = @assistant_demo_today + INTERVAL 365 DAY;

INSERT INTO demo_assistant_coupons
    (shop_key, title, discount_stage, min_spend_cents, discount_cents, stock, starts_at, ends_at)
VALUES
    ('noodle', '【演示】运河小面满30减5', 'MERCHANT_FIXED', 3000, 500, 30, @assistant_demo_start, @assistant_demo_end),
    ('noodle', '【演示】运河小面平台满40减4', 'PLATFORM_FIXED', 4000, 400, 15, @assistant_demo_start, @assistant_demo_end),
    ('tea', '【演示】桥西茶餐厅满80减10', 'MERCHANT_FIXED', 8000, 1000, 28, @assistant_demo_start, @assistant_demo_end),
    ('tea', '【演示】桥西茶餐厅平台满90减8', 'PLATFORM_FIXED', 9000, 800, 20, @assistant_demo_start, @assistant_demo_end),
    ('hotpot', '【演示】拱宸桥砂锅满120减12', 'MERCHANT_FIXED', 12000, 1200, 24, @assistant_demo_start, @assistant_demo_end),
    ('hotpot', '【演示】拱宸桥砂锅平台满130减15', 'PLATFORM_FIXED', 13000, 1500, 0, @assistant_demo_start, @assistant_demo_end),
    ('ktv_river', '【演示】运河回声满90减12', 'MERCHANT_FIXED', 9000, 1200, 32, @assistant_demo_start, @assistant_demo_end),
    ('ktv_river', '【演示】运河回声平台满95减8', 'PLATFORM_FIXED', 9500, 800, 18, @assistant_demo_start, @assistant_demo_end),
    ('ktv_star', '【演示】北岸星光满140减20', 'MERCHANT_FIXED', 14000, 2000, 12, @assistant_demo_start, @assistant_demo_end),
    ('ktv_star', '【演示】北岸星光预约满150减25', 'PLATFORM_FIXED', 15000, 2500, 12,
        @assistant_demo_today + INTERVAL 7 DAY, @assistant_demo_end),
    ('bbq', '【演示】蔡馬铜锅满150减15', 'MERCHANT_FIXED', 15000, 1500, 16, @assistant_demo_start, @assistant_demo_end),
    ('lamb', '【演示】羊老三满160减20', 'MERCHANT_FIXED', 16000, 2000, 20, @assistant_demo_start, @assistant_demo_end),
    ('lamb', '【演示】羊老三平台满180减10', 'PLATFORM_FIXED', 18000, 1000, 10, @assistant_demo_start, @assistant_demo_end),
    ('sushi', '【演示】浅草屋满120减12', 'MERCHANT_FIXED', 12000, 1200, 18, @assistant_demo_start, @assistant_demo_end),
    ('deer', '【演示】新白鹿满100减10', 'MERCHANT_FIXED', 10000, 1000, 30, @assistant_demo_start, @assistant_demo_end),
    ('deer', '【演示】新白鹿往期满110减8', 'PLATFORM_FIXED', 11000, 800, 10,
        @assistant_demo_today - INTERVAL 30 DAY, @assistant_demo_start),
    ('ktv_original', '【演示】开乐迪满120减15', 'MERCHANT_FIXED', 12000, 1500, 20, @assistant_demo_start, @assistant_demo_end);

INSERT INTO tb_coupon_activity
    (title, discount_stage, min_spend_cents, discount_cents, stock, starts_at, ends_at, status, rule_version)
SELECT seed.title, seed.discount_stage, seed.min_spend_cents, seed.discount_cents, seed.stock,
       seed.starts_at, seed.ends_at, 1, 1
FROM demo_assistant_coupons seed
JOIN demo_assistant_offers offer ON offer.shop_key = seed.shop_key AND offer.offer_id IS NOT NULL
WHERE NOT EXISTS (
    SELECT 1 FROM tb_coupon_activity existing WHERE BINARY existing.title = BINARY seed.title
);

UPDATE demo_assistant_coupons seed
SET activity_id = (
    SELECT MIN(activity.id) FROM tb_coupon_activity activity WHERE BINARY activity.title = BINARY seed.title
);

INSERT INTO tb_coupon_scope (coupon_activity_id, offer_id)
SELECT seed.activity_id, offer.offer_id
FROM demo_assistant_coupons seed
JOIN demo_assistant_offers offer ON offer.shop_key = seed.shop_key
WHERE seed.activity_id IS NOT NULL AND offer.offer_id IS NOT NULL
  AND NOT EXISTS (
      SELECT 1 FROM tb_coupon_scope existing
      WHERE existing.coupon_activity_id = seed.activity_id AND existing.offer_id = offer.offer_id
  );

-- 4. 单独创建模拟评价作者。手机号为无效占位值，内容均标记为模拟评价。
INSERT INTO tb_user (phone, nick_name, icon)
SELECT seed.phone, seed.nick_name, '/imgs/icons/default-icon.png'
FROM (
    SELECT '00000090001' AS phone, '演示用户·小林' AS nick_name
    UNION ALL SELECT '00000090002', '演示用户·阿舟'
    UNION ALL SELECT '00000090003', '演示用户·小满'
) seed
WHERE NOT EXISTS (SELECT 1 FROM tb_user existing WHERE existing.phone = seed.phone);

SET @assistant_demo_user_1 = (SELECT id FROM tb_user WHERE phone = '00000090001');
SET @assistant_demo_user_2 = (SELECT id FROM tb_user WHERE phone = '00000090002');
SET @assistant_demo_user_3 = (SELECT id FROM tb_user WHERE phone = '00000090003');

INSERT INTO demo_assistant_reviews (shop_key, note_text, comment_1, comment_2, comment_3)
VALUES
    ('noodle', '工作日下午来吃面，人少清静，适合聊天。门口临停位置很少。',
        '下午两点不用排队，环境安静。', '中午路边停车难，绕了一圈没有车位。', '服务热情，加汤很快。'),
    ('tea', '工作日下午坐在里面很安静，适合聊天。商场地库电梯直达。',
        '下午地库车位充足，停车方便，从地库坐电梯就到。', '周六晚到的时候停车难，等了一会才进闸。', '工作日午饭很快入座，店员服务热情。'),
    ('hotpot', '周六饭点店里比较吵，桌子靠得近，聊天要大声。',
        '周六傍晚排队很久，大约等了四十分钟。', '周末附近车位很少，不好停车。', '工作日午市很快入座，上菜速度可以。'),
    ('ktv_river', '下午小包厢的隔音还可以，休息时环境安静。停车可以直接下地库。',
        '停车方便，地库车位充足，有电梯。', '周六走廊很吵，开门后能听到旁边唱歌。', '工作日下午无需排队，服务热情。'),
    ('ktv_star', '周六晚小包需要等，进包厢前走廊很吵。',
        '周六晚不好停车，地库没有车位。', '预约的下午场不用排队。', '商场有电梯，推婴儿车能直接到店。'),
    ('bbq', '午场座位比较宽，但晚饭时烧烤区比较吵。',
        '上塘路临停位置少，晚饭点停车不方便。', '工作日午餐不用排队，服务热情。', '下午错峰来比较安静，能坐下来聊天。'),
    ('lamb', '工作日下午比较安静，周末饭点容易等位。',
        '商场地库停车方便，车位充足，电梯直达餐厅楼层。', '周末晚上排队很久，建议留出等位时间。', '工作日午间直接入座，适合聊天。'),
    ('sushi', '工作日午市吧台环境安静，周末靠通道的位置人多。',
        '从地库有电梯，带孩子走这条路方便。', '周六下午停车难，入口排了十分钟。', '午饭过后很快入座，店员服务热情。'),
    ('deer', '工作日午饭过后比较安静，晚高峰桌边会热闹。',
        '下午停车方便，商场地库有电梯。', '周末饭点排队很久，早点到比较好。', '服务热情，点菜时会提醒份量。'),
    ('ktv_original', '下午场到得早，包厢里环境安静，出门去洗手间能听到其他包厢。',
        '下午地库车位充足，很好停车。', '周六晚上走廊很吵，等候区有点挤。', '商场有电梯，下午到店不用排队。');

INSERT INTO tb_blog (shop_id, user_id, title, images, content, liked, comments)
SELECT shop.shop_id, @assistant_demo_user_1, CONCAT('【模拟评价】', shop.shop_name, '到店记录'),
       SUBSTRING_INDEX(real_shop.images, ',', 1), CONCAT('【模拟评价】', seed.note_text), 0, 3
FROM demo_assistant_reviews seed
JOIN demo_assistant_shops shop ON shop.shop_key = seed.shop_key
JOIN tb_shop real_shop ON real_shop.id = shop.shop_id
WHERE NOT EXISTS (
    SELECT 1 FROM tb_blog existing
    WHERE existing.shop_id = shop.shop_id AND existing.user_id = @assistant_demo_user_1
      AND BINARY existing.title = BINARY CONCAT('【模拟评价】', shop.shop_name, '到店记录')
);

UPDATE demo_assistant_reviews seed
JOIN demo_assistant_shops shop ON shop.shop_key = seed.shop_key
SET seed.blog_id = (
    SELECT MIN(blog.id) FROM tb_blog blog
    WHERE blog.shop_id = shop.shop_id AND blog.user_id = @assistant_demo_user_1
      AND BINARY blog.title = BINARY CONCAT('【模拟评价】', shop.shop_name, '到店记录')
);

INSERT INTO tb_blog_comments (user_id, blog_id, parent_id, answer_id, content, liked, status)
SELECT item.user_id, item.blog_id, 0, 0, item.content, 0, 0
FROM (
    SELECT seed.blog_id,
           ELT(slot.line_no, @assistant_demo_user_1, @assistant_demo_user_2, @assistant_demo_user_3) AS user_id,
           CONCAT('【模拟评价】', ELT(slot.line_no, seed.comment_1, seed.comment_2, seed.comment_3)) AS content
    FROM demo_assistant_reviews seed
    CROSS JOIN (SELECT 1 AS line_no UNION ALL SELECT 2 UNION ALL SELECT 3) slot
    WHERE seed.blog_id IS NOT NULL
) item
WHERE NOT EXISTS (
    SELECT 1 FROM tb_blog_comments existing
    WHERE existing.blog_id = item.blog_id AND existing.user_id = item.user_id
      AND existing.parent_id = 0 AND BINARY existing.content = BINARY item.content
);

COMMIT;

-- 5. 核对导入。原版完整库预期 10 家各有 1 个新增演示套餐，合计 17 张券、40 条可见评价。
-- shop_id 为 NULL 表示该原有商家在当前库中没有同名记录。
SELECT shop.shop_id, shop.shop_name, offer.offer_id, offer.price_cents,
       (SELECT COUNT(*) FROM tb_coupon_scope scope WHERE scope.offer_id = offer.offer_id) AS linked_coupons,
       (SELECT COUNT(*) FROM v_assistant_review_evidence evidence WHERE evidence.blog_id = review.blog_id) AS visible_reviews
FROM demo_assistant_shops shop
LEFT JOIN demo_assistant_offers offer ON offer.shop_key = shop.shop_key
LEFT JOIN demo_assistant_reviews review ON review.shop_key = shop.shop_key
ORDER BY shop.shop_id IS NULL, shop.shop_id;

-- 导入后按项目的 Redis 配置执行 DEL shop:geo:1 shop:geo:2。
-- 页面再次点击「找附近的店」时重建这两类 GEO 索引。
-- 评价入库后，在 assistant-agent 下用本地登录 Token 运行 review_index.py sync，同步评价向量索引。

DROP TEMPORARY TABLE demo_assistant_shops, demo_assistant_offers, demo_assistant_coupons, demo_assistant_reviews;
