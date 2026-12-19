package com.seckill.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/** 订单生命周期时间参数。paymentTimeout 是待支付订单有效期，timeoutReminderJitter 是延迟提醒附加抖动。 */
@Validated
@ConfigurationProperties("seckill.order")
public record OrderProperties(@NotNull Duration paymentTimeout,
                              @NotNull Duration timeoutReminderJitter) {

    @AssertTrue(message = "支付有效期至少为 1 秒，超时提醒抖动需在 0 到 10 秒之间")
    public boolean isDurationValid() {
        return paymentTimeout != null && timeoutReminderJitter != null
                && paymentTimeout.toMillis() >= 1000
                && !timeoutReminderJitter.isNegative()
                && timeoutReminderJitter.toMillis() <= 10_000;
    }
}
