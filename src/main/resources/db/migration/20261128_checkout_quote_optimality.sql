ALTER TABLE tb_checkout_quote
    ADD COLUMN optimality VARCHAR(9) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'exact'
        COMMENT 'exact 表示精确最优，heuristic 表示有界搜索',
    ADD CONSTRAINT ck_checkout_quote_optimality CHECK (optimality IN ('exact', 'heuristic'));
