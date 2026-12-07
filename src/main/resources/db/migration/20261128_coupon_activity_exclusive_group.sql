ALTER TABLE tb_coupon_activity
    ADD COLUMN exclusive_group VARCHAR(64) NULL
        COMMENT '优惠券互斥组编码，NULL 表示无互斥组';
