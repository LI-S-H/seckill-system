package com.seckill.enums;

/** 取消订单结果，由 Controller 映射为 HTTP 响应。 */
public enum OrderCancelResult {
    /** 本次本地事务完成取消。 */
    CANCELLED,
    /** 订单此前已取消，重复取消成功。 */
    ALREADY_CANCELLED,
    /** 订单已支付，不能取消。 */
    PAID,
    /** 订单创建失败，不能取消。 */
    FAILED,
    /** 订单不存在或不属于当前用户。 */
    NOT_FOUND,
    /** 超时入口发现订单尚未到期，本次不取消。 */
    NOT_DUE,
    /** 半消息明确未发送且未取消。 */
    UNAVAILABLE,
    /** 取消结果未知，需要查询确认。 */
    UNKNOWN
}
