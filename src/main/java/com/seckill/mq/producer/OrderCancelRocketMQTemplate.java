package com.seckill.mq.producer;

import org.apache.rocketmq.spring.annotation.ExtRocketMQTemplateConfiguration;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;

/**
 * 取消事务消息专用模板，与普通下单生产者隔离。
 * 回查监听器通过 orderCancelRocketMQTemplate 绑定到本模板的生产组。
 */
@Profile("cloud")
@ConditionalOnProperty(prefix = "seckill.mq", name = "cancel-enabled", havingValue = "true")
@ExtRocketMQTemplateConfiguration(value = "orderCancelRocketMQTemplate",
        group = "${seckill.mq.cancel-producer-group}")
public class OrderCancelRocketMQTemplate extends RocketMQTemplate {
}
