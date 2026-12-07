CREATE TABLE tb_review_evidence_meta (
    source_type VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_id BIGINT UNSIGNED NOT NULL,
    hidden BOOLEAN NOT NULL DEFAULT FALSE,
    verified_order_id BIGINT NULL COMMENT '运营核对后绑定的原始核销订单',
    PRIMARY KEY (source_type, source_id),
    CONSTRAINT ck_review_evidence_source CHECK (source_type IN ('BLOG', 'COMMENT')),
    CONSTRAINT fk_review_evidence_order FOREIGN KEY (verified_order_id) REFERENCES tb_voucher_order (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE tb_blog ADD INDEX idx_blog_review_shop (shop_id, id);
ALTER TABLE tb_blog_comments ADD INDEX idx_blog_comments_review (blog_id, status, id);

-- 导出、同步清单和展示前复核共用可见性、归属和核销规则。
CREATE SQL SECURITY INVOKER VIEW v_assistant_review_evidence AS
SELECT evidence.*,
       SHA2(JSON_ARRAY(source_type, source_id, blog_id, shop_id, title, review_text, created_at, verified_redeemed), 256) AS revision
FROM (
    SELECT 'BLOG' AS source_type, b.id AS source_id, b.id AS blog_id, b.shop_id, b.title,
           b.content COLLATE utf8mb4_unicode_ci AS review_text, b.create_time AS created_at,
           CASE WHEN v.shop_id = b.shop_id AND o.user_id = b.user_id AND o.status = 3
                       AND o.use_time <= b.create_time THEN 1 ELSE 0 END AS verified_redeemed
    FROM tb_blog b
    JOIN tb_shop shop ON shop.id = b.shop_id
    LEFT JOIN tb_review_evidence_meta bm ON bm.source_type = 'BLOG' AND bm.source_id = b.id
    LEFT JOIN tb_voucher_order o ON o.id = bm.verified_order_id
    LEFT JOIN tb_voucher v ON v.id = o.voucher_id
    WHERE COALESCE(bm.hidden, 0) = 0 AND b.shop_id > 0 AND TRIM(b.content) <> ''

    UNION ALL

    SELECT 'COMMENT', c.id, b.id, b.shop_id, NULL, c.content COLLATE utf8mb4_unicode_ci, c.create_time,
           CASE WHEN v.shop_id = b.shop_id AND o.user_id = c.user_id AND o.status = 3
                       AND o.use_time <= c.create_time THEN 1 ELSE 0 END
    FROM tb_blog_comments c
    JOIN tb_blog b ON b.id = c.blog_id
    JOIN tb_shop shop ON shop.id = b.shop_id
    LEFT JOIN tb_review_evidence_meta bm ON bm.source_type = 'BLOG' AND bm.source_id = b.id
    LEFT JOIN tb_review_evidence_meta cm ON cm.source_type = 'COMMENT' AND cm.source_id = c.id
    LEFT JOIN tb_blog_comments p ON p.id = c.parent_id AND p.blog_id = c.blog_id
    LEFT JOIN tb_review_evidence_meta pm ON pm.source_type = 'COMMENT' AND pm.source_id = p.id
    LEFT JOIN tb_voucher_order o ON o.id = cm.verified_order_id
    LEFT JOIN tb_voucher v ON v.id = o.voucher_id
    WHERE c.status = 0 AND COALESCE(bm.hidden, 0) = 0 AND COALESCE(cm.hidden, 0) = 0
          AND (c.parent_id = 0 OR (p.status = 0 AND COALESCE(pm.hidden, 0) = 0))
          AND b.shop_id > 0 AND TRIM(c.content) <> ''
) evidence;
