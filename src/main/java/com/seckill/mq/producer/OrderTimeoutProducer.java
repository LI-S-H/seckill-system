package com.seckill.mq.producer;

import com.seckill.config.OrderProperties;
import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderStatus;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderTimeoutMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

/** 订单超时提醒延迟消息生产者，使用独立延迟 Topic，不与非事务下单消息混用。 */
@Component
@Profile("cloud")
@ConditionalOnProperty(prefix = "seckill.order.timeout-reminder", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class OrderTimeoutProducer {
    private final RocketMQTemplate rocketMQTemplate;
    private final SeckillOrderMapper orders;
    private final OrderProperties properties;

    @Value("${seckill.mq.timeout-topic}")
    private String topic;

    @Value("${seckill.order.timeout-reminder.delay-level:15}")
    private int delayLevel;

    /** 将超时提醒包装为 Spring 消息，业务键使用原订单号。 */
    static Message<OrderTimeoutMessage> buildMessage(OrderTimeoutMessage message) {
        return MessageBuilder.withPayload(message)
                .setHeader(RocketMQHeaders.KEYS, Long.toString(message.orderId()))
                .build();
    }

    /** 发送订单超时提醒延迟消息。 */
    public void send(OrderTimeoutMessage message) {
        long orderId = message.orderId();
        int level = delayLevel >= 1 && delayLevel <= 18 ? delayLevel : 15;
        SeckillOrder order = orders.selectById(orderId);
        if (order == null || OrderStatus.fromCode(order.getStatus()) != OrderStatus.UNPAID) {
            return;
        }
        // 提醒只作加速，异步结果不影响原订单消费，也不做业务层重投。
        rocketMQTemplate.asyncSend(topic, buildMessage(message), new SendCallback() {
            @Override
            public void onSuccess(SendResult result) {
                if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
                    log.debug("订单 {} 超时提醒未确认，等待到期扫描", orderId);
                }
            }

            @Override
            public void onException(Throwable cause) {
                log.debug("订单 {} 超时提醒发送异常，等待到期扫描", orderId, cause);
            }
        }, 3000L, level);
    }
}
