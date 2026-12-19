package com.seckill.enums;

/** 模拟支付结果，由 Controller 映射为 HTTP 响应。 */
public enum OrderPayResult {
    /** 本次支付成功。 */
    PAID,
    /** 订单此前已支付，本次不修改支付时间。 */
    ALREADY_PAID,
    /** 订单已取消。 */
    CANCELLED,
    /** 订单创建失败。 */
    FAILED,
    /** 待支付订单已超过有效期。 */
    EXPIRED,
    /** 订单不存在或不属于当前用户。 */
    NOT_FOUND
}
