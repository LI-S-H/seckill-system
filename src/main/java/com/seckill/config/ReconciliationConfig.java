package com.seckill.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.validation.annotation.Validated;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(ReconciliationConfig.Settings.class)
@ConditionalOnProperty(prefix = "seckill.reconciliation", name = "enabled", havingValue = "true")
public class ReconciliationConfig {
    /** 扫描提示数、跨活动查询上限、两轮对账间隔（毫秒）。 */
    @Validated
    @ConfigurationProperties("seckill.reconciliation")
    public record Settings(@Positive int scanCount, @Positive @Max(500) int batchSize,
                           @Positive long intervalMs) {}

    /** 仅为对账锁创建客户端，复用项目的单机 Redis 连接参数，业务读写继续使用 Lettuce。 */
    @Bean(destroyMethod = "shutdown")
    RedissonClient reconciliationLocks(RedisProperties redis) {
        Config config = new Config();
        String protocol = redis.getSsl().isEnabled() ? "rediss://" : "redis://";
        config.useSingleServer()
                .setAddress(protocol + redis.getHost() + ":" + redis.getPort())
                .setDatabase(redis.getDatabase())
                .setUsername(redis.getUsername())
                .setPassword(redis.getPassword())
                .setConnectionMinimumIdleSize(1);
        return Redisson.create(config);
    }
}
