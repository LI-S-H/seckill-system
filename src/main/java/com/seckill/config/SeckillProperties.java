package com.seckill.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.NotNull;

import java.time.Duration;
import java.util.List;

/** scanCount 是扫描活动的建议数量，batchSize 是单次领取订单的硬上限，与 claim.lua 保持一致。 */
@Validated
@ConfigurationProperties("seckill.reservation")
public record SeckillProperties(@NotNull Duration retention,
                                @NotNull Duration retryDelay,
                                @NotNull Duration retryWindow,
                                @Positive int scanCount,
                                @Positive @Max(500) int batchSize) {

    public static final String ACTIVITIES = "seckill:activities";

    @AssertTrue(message = "缓存保留时长和重试间隔至少为 1 毫秒，补投窗口需大于首次延迟")
    public boolean isDurationValid() {
        return retention != null && retryDelay != null && retryWindow != null
                && retention.toMillis() > 0 && retryDelay.toMillis() > 0
                && retryWindow.toMillis() > retryDelay.toMillis();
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

    /** 超过补投窗口后等待人工核对的订单，按活动隔离。 */
    public static String failedKey(long activityId) {
        return "seckill:failed:{" + activityId + "}";
    }

    /** 抢购预扣、取消和异常补偿必须共享同一份用户购买标记。 */
    public static String buyersKey(long activityId) {
        return "seckill:buyers:{" + activityId + "}";
    }

    /** 按 Lua 的 KEYS 参数顺序返回活动、购买记录和待投递队列键。 */
    public static List<String> keys(long activityId) {
        return List.of(activityKey(activityId), buyersKey(activityId), pendingKey(activityId));
    }
}
