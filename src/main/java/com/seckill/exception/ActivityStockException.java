package com.seckill.exception;

/** 活动库存字段无法解析或不在合法范围内，业务层应转换为服务不可用。 */
public class ActivityStockException extends RuntimeException {
    public ActivityStockException() {
        super("活动库存异常");
    }
}
