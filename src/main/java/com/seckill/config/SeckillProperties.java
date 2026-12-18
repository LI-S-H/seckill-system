package com.seckill.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/** scanCount 是扫描活动的建议数量，batchSize 是单次领取订单的硬上限，与 claim.lua 保持一致。 */
@Validated
@ConfigurationProperties("seckill.reservation")
public record SeckillProperties(@NotNull Duration retention,
                                @NotNull Duration retryDelay,
                                @NotNull Duration retryWindow,
                                @Positive int scanCount,
                                @Positive @Max(500) int batchSize) {

    @AssertTrue(message = "缓存保留时长和重试间隔至少为 1 毫秒，补投窗口需大于首次延迟")
    public boolean isDurationValid() {
        return retention != null && retryDelay != null && retryWindow != null
                && retention.toMillis() > 0 && retryDelay.toMillis() > 0
                && retryWindow.toMillis() > retryDelay.toMillis();
    }
}
