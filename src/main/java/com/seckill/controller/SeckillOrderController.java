package com.seckill.controller;

import com.seckill.result.Result;
import com.seckill.service.SeckillOrderService;
import com.seckill.utils.UserHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/orders")
@RequiredArgsConstructor
public class SeckillOrderController {
    private final SeckillOrderService orders;

    /** 根据请求路径的正整数订单号查询本人已落库订单。 */
    @GetMapping("/{orderId}")
    public ResponseEntity<Result> detail(@PathVariable long orderId) {
        if (orderId <= 0) {
            return invalidId();
        }
        return orders.findOwned(orderId, UserHolder.getUser().getId())
                .map(detail -> ResponseEntity.ok(Result.ok(detail)))
                .orElseGet(() -> ResponseEntity.status(404).body(Result.fail("订单不存在")));
    }

    /** 非数字或超出长整型范围的订单号统一返回参数错误。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result> invalidId() {
        return ResponseEntity.badRequest().body(Result.fail("订单编号必须为正整数"));
    }
}
