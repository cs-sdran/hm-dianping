package com.hmdp.service;

import com.hmdp.dto.Result;
import com.hmdp.dto.ShopVerifyRequest;

public interface IShopVerificationService {
    Result verifyShops(ShopVerifyRequest request);
}
