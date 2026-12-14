package com.seckill.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 与订单表 status 约束保持一致。 */
@Getter
@RequiredArgsConstructor
public enum OrderStatus {
    UNPAID(1, "待支付"),
    PAID(2, "已支付"),
    CANCELLED(4, "已取消");

    private final int code;
    private final String label;
}
