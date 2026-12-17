package com.seckill.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 与订单表 status 约束保持一致。 */
@Getter
@RequiredArgsConstructor
public enum OrderStatus {
    UNPAID(1, "待支付"),
    PAID(2, "已支付"),
    CANCELLED(4, "已取消"),
    FAILED(5, "创建失败");

    private final int code;
    private final String label;

    /** 解析数据库状态码。未知状态必须保留异常记录，不能按已确认订单清理。 */
    public static OrderStatus fromCode(int code) {
        for (OrderStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        throw new IllegalArgumentException("未知订单状态 " + code);
    }
}
