package com.seckill.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

/** 超时扫描配置，仅在 seckill.order.timeout-scan.enabled=true 时装配。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OrderTimeoutConfig.Settings.class)
@ConditionalOnProperty(prefix = "seckill.order.timeout-scan", name = "enabled", havingValue = "true")
public class OrderTimeoutConfig {

    /** 每批扫描上限、单轮最多批次数和两轮扫描间隔（毫秒）。 */
    @Validated
    @ConfigurationProperties("seckill.order.timeout-scan")
    public record Settings(@Positive @Max(500) int batchSize,
                           @Positive int maxBatchesPerRun,
                           @Positive long intervalMs) {
    }
}
