package com.seckill.mq.producer;

import com.seckill.mq.config.OrderCancelRocketMQTemplate;
import com.seckill.mq.message.OrderCancelMessage;
import lombok.RequiredArgsConstructor;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

/** 取消订单事务消息生产者，业务键使用原订单号。 */
@Component
@Profile("cloud")
@ConditionalOnProperty(prefix = "seckill.mq", name = "cancel-enabled", havingValue = "true")
@RequiredArgsConstructor
public class OrderCancelProducer {
    private final OrderCancelRocketMQTemplate rocketMQTemplate;

    @Value("${seckill.mq.cancel-topic}")
    private String topic;

    /** 将取消消息包装为 Spring 消息，消息体交给模板转为 JSON。 */
    static Message<OrderCancelMessage> buildMessage(OrderCancelMessage message) {
        return MessageBuilder.withPayload(message)
                .setHeader(RocketMQHeaders.KEYS, Long.toString(message.orderId()))
                .build();
    }

    /**
     * 发送取消事务半消息并触发本地事务监听器。
     * 事务结果由调用方按 H2/H3 规则映射，不能仅凭本方法返回就视为取消成功。
     *
     * @param message 取消订单消息
     * @return RocketMQ 事务发送结果
     */
    public TransactionSendResult send(OrderCancelMessage message) {
        return rocketMQTemplate.sendMessageInTransaction(topic, buildMessage(message), message);
    }
}
