package com.seckill.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Lua 预扣结果的第一项。预扣成功仅表示请求已受理，订单仍需异步落库。 */
@Getter
@RequiredArgsConstructor
public enum SeckillResultCode {
    SUCCESS(0, "预扣成功"),
    ACTIVITY_UNAVAILABLE(1, "活动不存在或未就绪"),
    NOT_STARTED(2, "活动尚未开始"),
    ENDED(3, "活动已结束"),
    DUPLICATE(4, "重复购买"),
    SOLD_OUT(5, "库存不足"),
    CACHE_ERROR(6, "秒杀缓存数据异常");

    private final int code;
    private final String label;

    /** 将脚本状态码转换为枚举，未知状态返回 null。 */
    public static SeckillResultCode fromCode(int code) {
        for (SeckillResultCode status : SeckillResultCode.values()) {
            if (status.getCode() == code) {
                return status;
            }
        }
        return null;
    }
}
