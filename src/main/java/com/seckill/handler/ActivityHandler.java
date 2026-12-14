package com.seckill.handler;

import com.seckill.controller.ActivityController;
import com.seckill.result.Result;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/** 商品和活动请求单独处理，避免返回登录模块的提示。 */
@Order(0)
@RestControllerAdvice(assignableTypes = ActivityController.class)
public class ActivityHandler {
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result> business(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(Result.fail(error.getReason()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class})
    public ResponseEntity<Result> invalid() {
        return ResponseEntity.badRequest().body(Result.fail("请检查名称、编号、整数金额、库存和时间格式"));
    }

    @ExceptionHandler({RedisConnectionFailureException.class, RedisSystemException.class})
    public ResponseEntity<Result> unavailable() {
        return ResponseEntity.status(503).body(Result.fail("库存服务暂不可用，请稍后重试"));
    }
}
