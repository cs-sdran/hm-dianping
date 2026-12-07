-- 在已完成套餐、付费券和评价迁移的黑马点评本地库中执行。
-- 新店和模拟评价带有明确标记。相同演示条目重复执行时跳过，保留现有券和库存。
-- 脚本提交后输出演示秒杀券、剩余库存和搜索类别，供本地 Redis 同步使用。
SET NAMES utf8mb4;
SET @demo_previous_zone = @@SESSION.time_zone;
SET time_zone = '+08:00';
SET @demo_starts_at = CURRENT_DATE - INTERVAL 1 DAY;
SET @demo_ends_at = CURRENT_DATE + INTERVAL 365 DAY;

DROP TEMPORARY TABLE IF EXISTS demo_neighborhood_new_shops, demo_neighborhood_targets, demo_neighborhood_review_text;

CREATE TEMPORARY TABLE demo_neighborhood_new_shops (
    name VARCHAR(128) PRIMARY KEY,
    type_id BIGINT UNSIGNED NOT NULL,
    address VARCHAR(255) NOT NULL,
    x DOUBLE NOT NULL,
    y DOUBLE NOT NULL,
    avg_price INT NOT NULL,
    score INT NOT NULL,
    hours VARCHAR(32) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO demo_neighborhood_new_shops VALUES
    ('【演示】桥弄家常面', 1, '拱墅区桥弄演示铺位 C01', 120.150175, 30.334465, 26, 46, '08:00-22:00'),
    ('【演示】运河清汤鱼馆', 1, '拱墅区桥弄演示铺位 C02', 120.150685, 30.334525, 65, 47, '10:30-22:00'),
    ('【演示】晚风杭帮小馆', 1, '拱墅区桥弄演示铺位 C03', 120.148430, 30.334970, 68, 46, '10:30-22:30'),
    ('【演示】北岸牛肉火锅', 1, '拱墅区桥弄演示铺位 C04', 120.154710, 30.337750, 109, 48, '11:00-23:30'),
    ('【演示】拱宸桥手作寿司', 1, '拱墅区桥弄演示铺位 C05', 120.146600, 30.332170, 86, 45, '10:30-21:30'),
    ('【演示】大关砂锅粥', 1, '拱墅区桥弄演示铺位 C06', 120.152490, 30.328110, 42, 45, '09:30-23:00'),
    ('【演示】拾光咖啡简餐', 1, '拱墅区桥弄演示铺位 C07', 120.149100, 30.334330, 51, 48, '08:30-22:00'),
    ('【演示】街角西式烤鸡', 1, '拱墅区桥弄演示铺位 C08', 120.142680, 30.337540, 82, 46, '11:00-22:00'),
    ('【演示】桥西星河KTV', 2, '拱墅区桥弄演示铺位 D01', 120.150422, 30.334841, 52, 46, '00:00-24:00'),
    ('【演示】城北留声KTV', 2, '拱墅区桥弄演示铺位 D02', 120.145321, 30.334731, 75, 44, '00:00-24:00'),
    ('【演示】大关微风羽毛球馆', 4, '拱墅区桥弄演示铺位 D03', 120.151691, 30.332520, 38, 47, '08:00-23:00'),
    ('【演示】桥西小满轰趴馆', 9, '拱墅区桥弄演示铺位 D04', 120.148120, 30.331706, 96, 45, '09:30-23:00');

CREATE TEMPORARY TABLE demo_neighborhood_targets (
    shop_id BIGINT UNSIGNED PRIMARY KEY,
    type_id BIGINT UNSIGNED NOT NULL,
    offer_title VARCHAR(128) NOT NULL,
    merchant_title VARCHAR(128) NOT NULL,
    platform_title VARCHAR(128) NOT NULL,
    seckill_title VARCHAR(128) NOT NULL,
    price_cents BIGINT UNSIGNED NOT NULL,
    offer_id BIGINT UNSIGNED,
    seckill_id BIGINT UNSIGNED,
    blog_id BIGINT UNSIGNED,
    visible_comments INT UNSIGNED
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TEMPORARY TABLE demo_neighborhood_review_text (
    slot TINYINT UNSIGNED PRIMARY KEY,
    first_text VARCHAR(220) NOT NULL,
    second_text VARCHAR(220) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

INSERT INTO demo_neighborhood_review_text VALUES
    (1, '晚饭点附近车位很少，停车不方便，绕了两圈才停好。', '工作日下午地库车位充足，停车方便，走到店差不多五分钟。'),
    (2, '周末晚上去的，入口路窄，临时停车难。', '同行的人开车来，说下午地库很好停车。'),
    (3, '下午靠里面的位置比较安静，坐着可以慢慢聊天。', '周六人多，门口很吵，想聊天最好避开高峰。'),
    (4, '高峰快结束时进去，人少清静，正常音量说话就行。', '靠过道的座位比较嘈杂，聊久了得提高音量。'),
    (5, '周六傍晚排队很久，到店前可以先问问有多少人。', '工作日早点到不用排队，过了饭点更轻松。'),
    (6, '店员服务热情，关于套餐内容问了两次都耐心解释。', '忙的时候服务有点慢，找店员等了一阵。'),
    (7, '从地库上来有电梯，带长辈同行比较轻松。', '我们走的入口只能走楼梯，行动不便的话建议先问清入口。'),
    (8, '价目牌简明，结账的小票上能看到每项费用。', '问了才弄清套餐和单点的区别，进店时可以先确认。'),
    (9, '门口招牌比较醒目，从大路进入后很快就能看见。', '导航终点在侧门，沿外廊再往前走一小段才到。'),
    (10, '两个人来的，双人套餐比较合适，加一项就够了。', '三个人同行，先看套餐写的人数，再决定要不要单点。'),
    (11, '工作日午间直接入座，比周末去省了不少时间。', '傍晚等位很久，附近有地方可以坐着等。'),
    (12, '座位之间留了空间，坐里面比临街位置更安静。', '临街的位置听得到车声，要求环境安静可以换位置。'),
    (13, '雨天从地库一路有顶棚，停车后不用在室外走太久。', '遇到下雨时路边没有车位，从停车点走过来有一段路。'),
    (14, '团购价格容易算，问清可用日期再买会省事。', '有一张券只适用于指定套餐，选购之前记得核对名称。'),
    (15, '工作日下午进出方便，服务周到，有变化会提前说明。', '等得久时没人主动说明，问过才知道排到了哪里。'),
    (16, '店内灯光舒服，适合坐一会儿；入口附近人来人往。', '座位有一点紧凑，带大包建议放在靠边的位置。'),
    (17, '车位很少，建议错峰；我们旁边一辆车等了十分钟。', '晚一些到时车位充足，出口相对好找。'),
    (18, '跟着楼层指示牌能找到电梯，走到门口不到两分钟。', '电梯边的人比较多，赶时间可以留几分钟余量。'),
    (19, '我们提前问过到店时间，去的时候很快入座。', '未预约的几桌排队很久，下次准备先问清场次。'),
    (20, '坐下后服务热情，换位置和核对明细都处理得很快。', '交接时忙不过来，账单还是自己核对一遍比较稳妥。'),
    (21, '人少的时候环境安静，几个人说话互相都听得清。', '人多时走廊吵闹，找靠角落的位置好一些。'),
    (22, '来之前先看了营业时间，最好把路上用时也算进去。', '临近打烊时服务项目变少，打算晚到可以提前询问。'),
    (23, '附近公交下车后走一小段就到，出店打车也容易。', '进小路后有几个岔口，认准楼号比看导航箭头方便。'),
    (24, '优惠结算顺利，店员先确认套餐再帮忙核对抵扣。', '活动价有适用范围，试算页上列的适用套餐很有用。');

START TRANSACTION;

INSERT INTO tb_shop (name, type_id, images, area, address, x, y, avg_price, sold, comments, score, open_hours)
SELECT seed.name, seed.type_id, CONCAT('/imgs', category.icon), '拱宸桥/上塘',
       seed.address, seed.x, seed.y, seed.avg_price, 0, 0, seed.score, seed.hours
FROM demo_neighborhood_new_shops seed
JOIN tb_shop_type category ON category.id = seed.type_id
WHERE NOT EXISTS (SELECT 1 FROM tb_shop old WHERE BINARY old.name = BINARY seed.name);

-- 为库中每一家商家增加一个可试算套餐，包含已有店铺。
INSERT INTO demo_neighborhood_targets
    (shop_id, type_id, offer_title, merchant_title, platform_title, seckill_title, price_cents)
SELECT id, type_id,
       CONCAT('【演示扩充】', LEFT(name, 76), ' · ', CASE type_id WHEN 1 THEN '双人餐' WHEN 2 THEN '双人小包' ELSE '双人体验' END),
       CONCAT('【演示扩充】门店满45减6 · ', id),
       CONCAT('【演示扩充】平台满50减8 · ', id),
       CONCAT('【演示扩充】秒杀20元抵35元 · ', id),
       GREATEST(6000, LEAST(COALESCE(avg_price, 65), 200) * 200)
FROM tb_shop;

INSERT INTO tb_group_offer (shop_id, title, price_cents, serves_people, status, price_version)
SELECT seed.shop_id, seed.offer_title, seed.price_cents, 2, 1, 1
FROM demo_neighborhood_targets seed
WHERE NOT EXISTS (
    SELECT 1 FROM tb_group_offer old WHERE old.shop_id = seed.shop_id AND BINARY old.title = BINARY seed.offer_title
);

UPDATE demo_neighborhood_targets seed
SET offer_id = (
    SELECT MIN(id) FROM tb_group_offer offer
    WHERE offer.shop_id = seed.shop_id AND BINARY offer.title = BINARY seed.offer_title
);

INSERT INTO tb_group_offer_item (offer_id, item_name, quantity)
SELECT product.offer_id, product.item_name, 1
FROM (
    SELECT seed.offer_id,
           CASE WHEN slots.slot = 2 THEN '到店饮品'
                WHEN seed.type_id = 1 THEN '双人主餐'
                WHEN seed.type_id = 2 THEN '双人小包厢两小时'
                ELSE '双人体验项目' END AS item_name
    FROM demo_neighborhood_targets seed
    CROSS JOIN (SELECT 1 AS slot UNION ALL SELECT 2) slots
) product
WHERE NOT EXISTS (
    SELECT 1 FROM tb_group_offer_item old
    WHERE old.offer_id = product.offer_id AND BINARY old.item_name = BINARY product.item_name
);

-- 秒杀券沿用原券表，活动关联同一门店的套餐，并由试算识别已购买或需另购。
INSERT INTO tb_voucher (shop_id, title, sub_title, rules, pay_value, actual_value, type, status)
SELECT seed.shop_id, seed.seckill_title, '指定演示套餐可用',
       '购买价20元；适用套餐满60元可抵35元；每单限用一张；有效期见活动页。',
       2000, 3500, 1, 1
FROM demo_neighborhood_targets seed
WHERE NOT EXISTS (
    SELECT 1 FROM tb_voucher old WHERE old.shop_id = seed.shop_id AND BINARY old.title = BINARY seed.seckill_title
);

UPDATE demo_neighborhood_targets seed
SET seckill_id = (
    SELECT MIN(id) FROM tb_voucher voucher
    WHERE voucher.shop_id = seed.shop_id AND voucher.type = 1 AND BINARY voucher.title = BINARY seed.seckill_title
);

INSERT INTO tb_seckill_voucher (voucher_id, stock, begin_time, end_time)
SELECT seed.seckill_id, 18, @demo_starts_at, @demo_ends_at
FROM demo_neighborhood_targets seed
WHERE NOT EXISTS (SELECT 1 FROM tb_seckill_voucher old WHERE old.voucher_id = seed.seckill_id);

INSERT INTO tb_coupon_activity
    (title, discount_stage, min_spend_cents, discount_cents, stock, starts_at, ends_at, status, rule_version, seckill_voucher_id)
SELECT item.title, item.stage, item.threshold_cents, item.discount_cents,
       item.stock, @demo_starts_at, @demo_ends_at, 1, 1, item.seckill_voucher_id
FROM (
    SELECT CASE stage.slot WHEN 1 THEN seed.merchant_title WHEN 2 THEN seed.platform_title ELSE seed.seckill_title END AS title,
           CASE stage.slot WHEN 1 THEN 'MERCHANT_FIXED' WHEN 2 THEN 'PLATFORM_FIXED' ELSE 'VOUCHER_FIXED' END AS stage,
           CASE stage.slot WHEN 1 THEN 4500 WHEN 2 THEN 5000 ELSE 6000 END AS threshold_cents,
           CASE stage.slot WHEN 1 THEN 600 WHEN 2 THEN 800 ELSE 3500 END AS discount_cents,
           CASE stage.slot WHEN 1 THEN 30 WHEN 2 THEN 24 ELSE 0 END AS stock,
           CASE stage.slot WHEN 3 THEN seed.seckill_id END AS seckill_voucher_id
    FROM demo_neighborhood_targets seed
    CROSS JOIN (SELECT 1 AS slot UNION ALL SELECT 2 UNION ALL SELECT 3) stage
) item
WHERE NOT EXISTS (SELECT 1 FROM tb_coupon_activity old WHERE BINARY old.title = BINARY item.title);

INSERT INTO tb_coupon_scope (coupon_activity_id, offer_id)
SELECT activity.id, seed.offer_id
FROM demo_neighborhood_targets seed
JOIN tb_coupon_activity activity
  ON BINARY activity.title IN (BINARY seed.merchant_title, BINARY seed.platform_title, BINARY seed.seckill_title)
WHERE NOT EXISTS (
    SELECT 1 FROM tb_coupon_scope old WHERE old.coupon_activity_id = activity.id AND old.offer_id = seed.offer_id
);

-- 八个模拟作者使用无效占位手机号。每店写一篇笔记和 24 条独立评论。
INSERT INTO tb_user (phone, nick_name, icon)
SELECT CONCAT('0000013', LPAD(slot, 4, '0')), CONCAT('演示访客', slot), '/imgs/icons/default-icon.png'
FROM demo_neighborhood_review_text seed
WHERE slot <= 8
  AND NOT EXISTS (SELECT 1 FROM tb_user old WHERE old.phone = CONCAT('0000013', LPAD(seed.slot, 4, '0')));

SET @demo_blog_user = (SELECT id FROM tb_user WHERE phone = '00000130001');
SET @demo_blog_title = '【模拟评价】到店体验补充';

INSERT INTO tb_blog (shop_id, user_id, title, images, content, liked, comments)
SELECT shop.id, @demo_blog_user, @demo_blog_title, SUBSTRING_INDEX(shop.images, ',', 1),
       '【模拟评价】记录不同时段到店的体验。下方评论包括停车、排队、环境、服务和到店路线。',
       0, 24
FROM tb_shop shop
JOIN demo_neighborhood_targets seed ON seed.shop_id = shop.id
WHERE NOT EXISTS (
    SELECT 1 FROM tb_blog old
    WHERE old.shop_id = shop.id AND old.user_id = @demo_blog_user AND BINARY old.title = BINARY @demo_blog_title
);

UPDATE demo_neighborhood_targets seed
SET blog_id = (
    SELECT MIN(id) FROM tb_blog blog
    WHERE blog.shop_id = seed.shop_id AND blog.user_id = @demo_blog_user AND BINARY blog.title = BINARY @demo_blog_title
);

INSERT INTO tb_blog_comments (user_id, blog_id, parent_id, answer_id, content, liked, status)
SELECT entry.user_id, entry.blog_id, 0, 0, entry.content, 0, 0
FROM (
    SELECT writer.id AS user_id, seed.blog_id,
           CONCAT('【模拟评价】', CASE WHEN MOD(seed.shop_id + FLOOR((sample.slot - 1) / 2), 4) < 2
                                   THEN sample.first_text ELSE sample.second_text END) AS content
    FROM demo_neighborhood_targets seed
    CROSS JOIN demo_neighborhood_review_text sample
    JOIN tb_user writer ON writer.phone = CONCAT('0000013', LPAD(MOD(sample.slot - 1, 8) + 1, 4, '0'))
) entry
WHERE NOT EXISTS (
    SELECT 1 FROM tb_blog_comments old
    WHERE old.blog_id = entry.blog_id AND old.user_id = entry.user_id AND old.parent_id = 0
      AND BINARY old.content = BINARY entry.content
);

UPDATE demo_neighborhood_targets seed
SET visible_comments = (
    SELECT COUNT(*) FROM v_assistant_review_evidence evidence
    WHERE evidence.shop_id = seed.shop_id AND evidence.source_type = 'COMMENT'
);

UPDATE tb_shop shop
JOIN demo_neighborhood_targets seed ON seed.shop_id = shop.id
SET shop.comments = GREATEST(shop.comments, seed.visible_comments);

COMMIT;

SELECT 'summary' AS row_type, COUNT(*) AS shops, COUNT(offer_id) AS demo_offers, COUNT(seckill_id) AS demo_seckill
FROM demo_neighborhood_targets;

SELECT 'redis_stock' AS row_type, stock.voucher_id, stock.stock
FROM demo_neighborhood_targets seed
JOIN tb_seckill_voucher stock ON stock.voucher_id = seed.seckill_id
ORDER BY stock.voucher_id;

SELECT 'geo' AS row_type, shop.type_id, shop.id, shop.x, shop.y
FROM demo_neighborhood_new_shops seed
JOIN tb_shop shop ON BINARY shop.name = BINARY seed.name
ORDER BY shop.type_id, shop.id;

DROP TEMPORARY TABLE demo_neighborhood_new_shops, demo_neighborhood_targets, demo_neighborhood_review_text;
SET time_zone = @demo_previous_zone;
