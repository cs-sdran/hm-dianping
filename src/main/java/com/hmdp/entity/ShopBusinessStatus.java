package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("tb_shop_business_status")
public class ShopBusinessStatus {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long shopId;
    private Status status;
    private LocalDateTime startsAt;
    private LocalDateTime endsAt;
    private LocalDateTime confirmedAt;
    private String reason;

    public enum Status {
        OPEN, TEMPORARILY_CLOSED
    }
}
