package com.seckill.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.producer.OrderConflictProducer;
import com.seckill.service.OrderTransactionService;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class OrderCreateConsumerTest {
    // 只验证监听器注册条件和配置解析，不启动真实 Broker 订阅。
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withBean(OrderTransactionService.class, () -> mock(OrderTransactionService.class))
            .withBean(SeckillOrderMapper.class, () -> mock(SeckillOrderMapper.class))
            .withBean(ObjectMapper.class, ObjectMapper::new)
            .withBean(OrderConflictProducer.class, () -> mock(OrderConflictProducer.class))
            .withUserConfiguration(OrderCreateConsumer.class);

    @Test
    void requiresCloudProfileAndExplicitOptIn() {
        runner.withPropertyValues("spring.profiles.active=cloud")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(OrderCreateConsumer.class));
        runner.withPropertyValues("seckill.mq.consumer-enabled=true")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(OrderCreateConsumer.class));
        runner.withPropertyValues("spring.profiles.active=cloud", "seckill.mq.consumer-enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(OrderCreateConsumer.class));
    }

    @Test
    void usesDefaultPullIntervalAndAllowsImmediatePulls() {
        var cloud = runner.withPropertyValues("spring.profiles.active=cloud", "seckill.mq.consumer-enabled=true");
        cloud.run(ctx -> {
            var client = new DefaultMQPushConsumer("interval-default");
            ctx.getBean(OrderCreateConsumer.class).prepareStart(client);
            assertThat(client.getPullInterval()).isEqualTo(60L);
        });
        cloud.withPropertyValues("SECKILL_ORDER_PULL_INTERVAL_MS=0").run(ctx -> {
            var client = new DefaultMQPushConsumer("interval-zero");
            ctx.getBean(OrderCreateConsumer.class).prepareStart(client);
            assertThat(client.getPullInterval()).isZero();
        });
        cloud.withPropertyValues("SECKILL_ORDER_PULL_INTERVAL_MS=25").run(ctx -> {
            var client = new DefaultMQPushConsumer("interval-custom");
            ctx.getBean(OrderCreateConsumer.class).prepareStart(client);
            assertThat(client.getPullInterval()).isEqualTo(25L);
        });
    }

    @Test
    void resolvesListenerTopicAndConsumerGroup() {
        runner.withPropertyValues("spring.profiles.active=cloud", "seckill.mq.consumer-enabled=true",
                "SECKILL_ORDER_TOPIC=integration-topic", "SECKILL_ORDER_CONSUMER_GROUP=integration-consumers")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(OrderCreateConsumer.class);
                    var listener = OrderCreateConsumer.class.getAnnotation(RocketMQMessageListener.class);
                    assertThat(listener.maxReconsumeTimes()).isEqualTo(3);
                    var env = ctx.getEnvironment();
                    assertThat(env.resolveRequiredPlaceholders(listener.topic())).isEqualTo("integration-topic");
                    assertThat(env.resolveRequiredPlaceholders(listener.consumerGroup())).isEqualTo("integration-consumers");
                });
    }
}
