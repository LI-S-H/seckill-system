package com.seckill.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/** 订单从创建到支付截止的有效期。 */
@Validated
@ConfigurationProperties("seckill.order")
public record OrderProperties(@NotNull Duration paymentTimeout) {

    @AssertTrue(message = "支付有效期至少为 1 秒")
    public boolean isDurationValid() {
        return paymentTimeout != null && paymentTimeout.toMillis() >= 1000;
    }
}
