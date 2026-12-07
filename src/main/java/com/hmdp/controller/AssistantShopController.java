package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.dto.ShopSearchRequest;
import com.hmdp.dto.ShopVerifyRequest;
import com.hmdp.service.IShopService;
import com.hmdp.service.IShopVerificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal/assistant/shops")
@RequiredArgsConstructor
public class AssistantShopController {

    private final IShopService shopService;
    private final IShopVerificationService shopVerificationService;

    @PostMapping("/search")
    public ResponseEntity<Result> search(@RequestBody ShopSearchRequest request) {
        Result result = shopService.searchNearbyShops(request);
        ResponseEntity.BodyBuilder response = ResponseEntity.ok();
        if (Boolean.TRUE.equals(result.getSuccess()) && StringUtils.hasText(request.getFoodKeyword())) {
            response.header("X-Hmdp-Food-Filter", "applied");
        }
        return response.body(result);
    }

    @PostMapping("/verify")
    public Result verify(@RequestBody ShopVerifyRequest request) {
        return shopVerificationService.verifyShops(request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result invalidBody() {
        return Result.fail("请求格式不正确，到店时间须包含时区偏移");
    }
}
