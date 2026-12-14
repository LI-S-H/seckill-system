package com.seckill.exception;

public class StockInsufficientException extends RuntimeException {
    public StockInsufficientException(long activityId) {
        super("活动" + activityId + "库存不足");
    }
}
