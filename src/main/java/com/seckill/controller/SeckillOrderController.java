package com.seckill.controller;

import com.seckill.enums.OrderCancelReason;
import com.seckill.enums.OrderCancelResult;
import com.seckill.enums.OrderPayResult;
import com.seckill.result.Result;
import com.seckill.service.SeckillOrderService;
import com.seckill.utils.UserHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/orders")
@RequiredArgsConstructor
public class SeckillOrderController {
    private final SeckillOrderService orders;

    /** 模拟支付本人待支付订单。 */
    @PostMapping("/{orderId}/pay")
    public ResponseEntity<Result> pay(@PathVariable long orderId) {
        if (orderId <= 0) {
            return invalidId();
        }
        return payResponse(orders.pay(orderId, UserHolder.getUser().getId()));
    }

    /** 主动取消本人待支付订单，仅表示 MySQL 取消，Redis 库存异步释放。 */
    @PostMapping("/{orderId}/cancel")
    public ResponseEntity<Result> cancel(@PathVariable long orderId) {
        if (orderId <= 0) {
            return invalidId();
        }
        return cancelResponse(orders.cancel(orderId, UserHolder.getUser().getId(), OrderCancelReason.USER));
    }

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

    private ResponseEntity<Result> payResponse(OrderPayResult result) {
        return switch (result) {
            case PAID, ALREADY_PAID -> ResponseEntity.ok(Result.ok(result.name()));
            case CANCELLED -> ResponseEntity.status(HttpStatus.CONFLICT).body(Result.fail("订单已取消"));
            case FAILED -> ResponseEntity.status(HttpStatus.CONFLICT).body(Result.fail("订单创建失败"));
            case EXPIRED -> ResponseEntity.status(HttpStatus.CONFLICT).body(Result.fail("订单已过期"));
            case NOT_FOUND -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Result.fail("订单不存在"));
        };
    }

    private ResponseEntity<Result> cancelResponse(OrderCancelResult result) {
        return switch (result) {
            case CANCELLED, ALREADY_CANCELLED -> ResponseEntity.ok(Result.ok(result.name()));
            case PAID -> ResponseEntity.status(HttpStatus.CONFLICT).body(Result.fail("订单已支付"));
            case FAILED -> ResponseEntity.status(HttpStatus.CONFLICT).body(Result.fail("订单创建失败"));
            case NOT_FOUND -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Result.fail("订单不存在"));
            case NOT_DUE -> ResponseEntity.status(HttpStatus.CONFLICT).body(Result.fail("订单尚未到期"));
            case UNAVAILABLE -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Result.fail("取消服务暂不可用，请稍后重试"));
            case UNKNOWN -> ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(Result.fail("取消结果待确认，请查询订单"));
        };
    }

    /** 非数字或超出长整型范围的订单号统一返回参数错误。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result> invalidId() {
        return ResponseEntity.badRequest().body(Result.fail("订单编号必须为正整数"));
    }
}
