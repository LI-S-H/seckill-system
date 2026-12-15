package com.seckill.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import jakarta.validation.constraints.AssertTrue;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.NotNull;

import java.time.Duration;
import java.util.List;

/** 活动结束后保留时间与首次补投延迟。相同活动的三个键使用相同的 Redis 哈希标签。 */
@Validated
@ConfigurationProperties("seckill.reservation")
public record SeckillProperties(@NotNull Duration retention,
                                @NotNull Duration retryDelay) {

    @AssertTrue(message = "缓存保留时长和重试间隔至少为 1 毫秒")
    public boolean isDurationValid() {
        return retention != null && retryDelay != null && retention.toMillis() > 0 && retryDelay.toMillis() > 0;
    }

    /** 根据活动编号生成预热和查询共用的 Hash 键。 */
    public static String activityKey(long activityId) {
        return "seckill:activity:{" + activityId + "}";
    }

    /** 仅用于发布事务，抢购脚本不访问该键。 */
    public static String preparingKey(long activityId) {
        return "seckill:preparing:{" + activityId + "}";
    }

    /** 生产者确认投递时使用与预扣脚本相同的待投递键。 */
    public static String pendingKey(long activityId) {
        return "seckill:pending:{" + activityId + "}";
    }

    /** 按 Lua 的 KEYS 参数顺序返回活动、购买记录和待投递队列键。 */
    public static List<String> keys(long activityId) {
        String tag = "{" + activityId + "}";
        return List.of(activityKey(activityId), "seckill:buyers:" + tag, pendingKey(activityId));
    }
}
