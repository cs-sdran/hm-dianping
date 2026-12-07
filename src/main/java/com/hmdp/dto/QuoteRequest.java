package com.hmdp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import lombok.Data;

@Data 
public class QuoteRequest {

  @JsonProperty ("offer_id")
  private Long offerId;

  @JsonProperty ("quantity")
  private  Integer quantity;
  
}
