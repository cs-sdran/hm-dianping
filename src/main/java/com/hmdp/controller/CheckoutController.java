package com.hmdp.controller;

import com.hmdp.dto.QuoteRequest;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.service.IQuoteService;
import com.hmdp.utils.UserHolder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.List;

@RestController
@RequestMapping("/checkout")
public class CheckoutController {

    @Resource
    private IQuoteService quoteService;

    @PostMapping("/quotes")
    public Result createQuote(@RequestBody QuoteRequest quoteRequest) {
        // 登录拦截器从会话恢复用户，报价归属使用这个身份。
        return quoteService.createQuote(quoteRequest, currentUserId());
    }

    @PostMapping("/quotes/compare")
    public Result compareQuotes(@RequestBody List<QuoteRequest> requests) {
        return quoteService.compareQuotes(requests, currentUserId());
    }

    @PostMapping("/quotes/{quote_id}/verify")
    public Result verifyQuote(@PathVariable("quote_id") String quoteId) {
        return quoteService.verifyQuote(quoteId, currentUserId());
    }

    private Long currentUserId() {
        UserDTO user = UserHolder.getUser();
        return user == null ? null : user.getId();
    }
}
