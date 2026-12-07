package com.hmdp.controller;


import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.payment.LocalVoucherPaymentAdapter;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.UserHolder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * <p>
 *  前端控制器
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@RestController
@RequestMapping("/voucher-order")
public class VoucherOrderController {

    @Resource
    private IVoucherOrderService voucherOrderService;

    @Resource
    private LocalVoucherPaymentAdapter localVoucherPaymentAdapter;

    @Value("${hmdp.payment.mock-enabled:false}")
    private boolean mockPaymentEnabled;

    @PostMapping("seckill/{id}")
    public Result seckillVoucher(@PathVariable("id") Long voucherId) {

        return voucherOrderService.seckillVoucher(voucherId);
    }

    @PostMapping("/{order_id}/mock-pay")
    public Result mockPay(@PathVariable("order_id") long orderId) {
        if (!mockPaymentEnabled) {
            return Result.fail("本地模拟支付未启用");
        }
        UserDTO user = UserHolder.getUser();
        return localVoucherPaymentAdapter.pay(orderId, user == null ? null : user.getId());
    }
}
