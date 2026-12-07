package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.TableName;

import lombok.Data;
import lombok.experimental.Accessors;

@Data 
@TableName ("tb_group_offer")
@Accessors (chain = true)
public class GroupOffer {

    private Long id;
  
    private Long shopId;
 
    private String title;
  
    private Long priceCents;
   
    private Integer servesPeople;

    private Integer status;
 
    private Integer priceVersion;
}
