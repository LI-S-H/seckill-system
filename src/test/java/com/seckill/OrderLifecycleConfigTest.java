package com.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.config.OrderProperties;
import com.seckill.config.OrderTimeoutConfig;
import com.seckill.config.SeckillProperties;
import com.seckill.job.OrderTimeoutJob;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.config.OrderCancelRocketMQTemplate;
import com.seckill.mq.consumer.OrderReleaseConsumer;
import com.seckill.mq.consumer.OrderTimeoutConsumer;
import com.seckill.mq.producer.OrderCancelProducer;
import com.seckill.mq.producer.OrderConflictProducer;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.mq.transaction.OrderCancelTransactionListener;
import com.seckill.redis.OrderReleaseRedis;
import com.seckill.service.OrderTransactionService;
import com.seckill.service.SeckillOrderService;
import org.apache.rocketmq.spring.annotation.ExtRocketMQTemplateConfiguration;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.annotation.RocketMQTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class OrderLifecycleConfigTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withBean(OrderTransactionService.class, () -> mock(OrderTransactionService.class))
            .withBean(SeckillOrderMapper.class, () -> mock(SeckillOrderMapper.class))
            .withBean(ObjectMapper.class, () -> new ObjectMapper())
            .withBean(OrderReleaseRedis.class, () -> mock(OrderReleaseRedis.class))
            .withBean(ActivityMapper.class, () -> mock(ActivityMapper.class))
            .withBean(SeckillOrderService.class, () -> mock(SeckillOrderService.class))
            .withBean("rocketMQTemplate", RocketMQTemplate.class, () -> mock(RocketMQTemplate.class))
            .withBean(SeckillProperties.class, () -> new SeckillProperties(
                    Duration.ofHours(24), Duration.ofSeconds(5), Duration.ofSeconds(30), 100, 500))
            .withBean(OrderProperties.class, () -> new OrderProperties(Duration.ofMinutes(20)))
            .withUserConfiguration(OrderCancelRocketMQTemplate.class, OrderCancelProducer.class,
                    OrderCancelTransactionListener.class, OrderReleaseConsumer.class,
                    OrderTimeoutConsumer.class, OrderTimeoutProducer.class, OrderTimeoutJob.class,
                    OrderTimeoutConfig.class, OrderConflictProducer.class);

    @Test
    void mqComponentsStayDisabledWithoutCloudProfileOrExplicitFlags() {
        runner.withPropertyValues(
                        "seckill.mq.cancel-enabled=true",
                        "seckill.mq.release-consumer-enabled=true",
                        "seckill.mq.timeout-consumer-enabled=true",
                        "seckill.order.timeout-reminder.enabled=true",
                        "seckill.order.timeout-scan.enabled=true")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(OrderCancelRocketMQTemplate.class);
                    assertThat(ctx).doesNotHaveBean(OrderCancelProducer.class);
                    assertThat(ctx).doesNotHaveBean(OrderCancelTransactionListener.class);
                    assertThat(ctx).doesNotHaveBean(OrderReleaseConsumer.class);
                    assertThat(ctx).doesNotHaveBean(OrderTimeoutConsumer.class);
                    assertThat(ctx).doesNotHaveBean(OrderTimeoutProducer.class);
                    assertThat(ctx).doesNotHaveBean(OrderTimeoutJob.class);
                });
        runner.withPropertyValues("spring.profiles.active=cloud")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(OrderCancelRocketMQTemplate.class);
                    assertThat(ctx).doesNotHaveBean(OrderCancelProducer.class);
                    assertThat(ctx).doesNotHaveBean(OrderCancelTransactionListener.class);
                    assertThat(ctx).doesNotHaveBean(OrderReleaseConsumer.class);
                    assertThat(ctx).doesNotHaveBean(OrderTimeoutConsumer.class);
                    assertThat(ctx).doesNotHaveBean(OrderTimeoutProducer.class);
                    assertThat(ctx).doesNotHaveBean(OrderTimeoutJob.class);
                });
    }

    @Test
    void registersCloudComponentsAndResolvesTopicsGroupsAndTemplateBinding() {
        runner.withPropertyValues(
                        "spring.profiles.active=cloud",
                        "seckill.mq.cancel-enabled=true",
                        "seckill.mq.consumer-enabled=true",
                        "seckill.mq.cancel-producer-group=test-cancel-group",
                        "seckill.mq.cancel-topic=test-cancel-topic",
                        "seckill.mq.release-consumer-enabled=true",
                        "seckill.mq.release-consumer-group=test-release-group",
                        "seckill.mq.timeout-consumer-enabled=true",
                        "seckill.mq.timeout-topic=test-timeout-topic",
                        "seckill.mq.timeout-consumer-group=test-timeout-group",
                        "seckill.order.timeout-reminder.enabled=true",
                        "seckill.order.timeout-scan.interval-ms=3600000")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(OrderCancelRocketMQTemplate.class);
                    assertThat(ctx).hasBean("orderCancelRocketMQTemplate");
                    assertThat(ctx).hasSingleBean(OrderConflictProducer.class);
                    assertThat(ctx).hasSingleBean(OrderCancelProducer.class);
                    assertThat(ctx).hasSingleBean(OrderCancelTransactionListener.class);
                    assertThat(ctx).hasSingleBean(OrderReleaseConsumer.class);
                    assertThat(ctx).hasSingleBean(OrderTimeoutConsumer.class);
                    assertThat(ctx).hasSingleBean(OrderTimeoutProducer.class);
                    assertThat(ctx).hasSingleBean(OrderTimeoutJob.class);

                    var template = OrderCancelRocketMQTemplate.class
                            .getAnnotation(ExtRocketMQTemplateConfiguration.class);
                    assertThat(template.value()).isEqualTo("orderCancelRocketMQTemplate");
                    assertThat(ctx.getEnvironment().resolveRequiredPlaceholders(template.group()))
                            .isEqualTo("test-cancel-group");
                    var listener = OrderCancelTransactionListener.class
                            .getAnnotation(RocketMQTransactionListener.class);
                    assertThat(listener.rocketMQTemplateBeanName()).isEqualTo("orderCancelRocketMQTemplate");

                    var release = OrderReleaseConsumer.class.getAnnotation(RocketMQMessageListener.class);
                    assertThat(ctx.getEnvironment().resolveRequiredPlaceholders(release.topic()))
                            .isEqualTo("test-cancel-topic");
                    assertThat(ctx.getEnvironment().resolveRequiredPlaceholders(release.consumerGroup()))
                            .isEqualTo("test-release-group");
                    assertThat(release.maxReconsumeTimes()).isEqualTo(3);

                    var timeout = OrderTimeoutConsumer.class.getAnnotation(RocketMQMessageListener.class);
                    assertThat(ctx.getEnvironment().resolveRequiredPlaceholders(timeout.topic()))
                            .isEqualTo("test-timeout-topic");
                    assertThat(ctx.getEnvironment().resolveRequiredPlaceholders(timeout.consumerGroup()))
                            .isEqualTo("test-timeout-group");
                    assertThat(timeout.maxReconsumeTimes()).isEqualTo(3);

                    var scheduled = OrderTimeoutJob.class.getMethod("run").getAnnotation(Scheduled.class);
                    assertThat(ctx.getEnvironment().resolveRequiredPlaceholders(scheduled.fixedDelayString()))
                            .isEqualTo("3600000");
                });
    }

    @Test
    void allowsDisablingScanOnOtherCloudInstances() {
        runner.withPropertyValues("spring.profiles.active=cloud", "seckill.mq.cancel-enabled=true",
                        "SECKILL_TIMEOUT_SCAN_ENABLED=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(OrderTimeoutJob.class));
    }

    @Test
    void bindsOrderPropertiesAndTimeoutScanSettings() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(OrderPropertiesConfig.class)
                .run(ctx -> {
                    var properties = ctx.getBean(OrderProperties.class);
                    assertThat(properties.paymentTimeout()).isEqualTo(Duration.ofMinutes(20));
                });
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("seckill.order.timeout-scan.enabled=true")
                .withUserConfiguration(OrderTimeoutConfig.class)
                .run(ctx -> {
                    var settings = ctx.getBean(OrderTimeoutConfig.Settings.class);
                    assertThat(settings.batchSize()).isEqualTo(500);
                    assertThat(settings.maxBatchesPerRun()).isEqualTo(20);
                    assertThat(settings.intervalMs()).isEqualTo(30000L);
                });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(OrderProperties.class)
    static class OrderPropertiesConfig {
    }
}
