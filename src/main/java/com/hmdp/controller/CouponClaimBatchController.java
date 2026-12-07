package com.hmdp.controller;

import com.hmdp.dto.ClaimBatchRequest;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.service.ICouponClaimBatchService;
import com.hmdp.service.IQuoteService;
import com.hmdp.utils.UserHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

@RestController
@RequestMapping("/coupon-claim-batches")
public class CouponClaimBatchController {

    @Resource
    private ICouponClaimBatchService claimBatchService;

    @Resource
    private IQuoteService quoteService;

    @PostMapping
    public Result submitBatch(@RequestBody ClaimBatchRequest request) {
        return claimBatchService.submitBatch(request, currentUserId());
    }

    @GetMapping("/{batch_id}")
    public Result getBatch(@PathVariable("batch_id") Long batchId) {
        return claimBatchService.getBatch(batchId, currentUserId());
    }

    @PostMapping("/{batch_id}/requote")
    public Result requoteAfterClaim(@PathVariable("batch_id") Long batchId) {
        return quoteService.requoteAfterClaim(batchId, currentUserId());
    }

    private Long currentUserId() {
        UserDTO user = UserHolder.getUser();
        return user == null ? null : user.getId();
    }
}
