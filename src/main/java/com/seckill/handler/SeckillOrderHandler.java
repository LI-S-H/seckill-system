package com.seckill.handler;

import com.seckill.controller.SeckillOrderController;
import com.seckill.result.Result;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/** 订单接口独立处理业务异常，避免落入登录参数校验提示。 */
@Order(0)
@RestControllerAdvice(assignableTypes = SeckillOrderController.class)
public class SeckillOrderHandler {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result> business(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Result.fail(error.getReason()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<Result> invalid() {
        return ResponseEntity.badRequest().body(Result.fail("订单编号必须为正整数"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Result> invalidArgument() {
        return ResponseEntity.badRequest().body(Result.fail("订单请求参数错误"));
    }

    /** 未完成的 TODO 路径必须明确失败，不能返回成功或静默通过。 */
    @ExceptionHandler(UnsupportedOperationException.class)
    public ResponseEntity<Result> notImplemented() {
        return ResponseEntity.status(503).body(Result.fail("订单生命周期功能暂不可用"));
    }
}
