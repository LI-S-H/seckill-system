package com.seckill.mq.producer;

import com.seckill.mq.message.OrderCreateMessage;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

/** 人工核对入口。未确认转移成功时，调用方必须保留原消息重试资格。 */
@Component
@Profile("cloud")
@ConditionalOnProperty(prefix = "seckill.mq", name = "consumer-enabled", havingValue = "true")
public class OrderConflictProducer {
    private final RocketMQTemplate mq;
    private final String topic;

    public OrderConflictProducer(@Qualifier("rocketMQTemplate") RocketMQTemplate mq,
                                 @Value("${seckill.mq.conflict-topic}") String topic,
                                 @Value("${seckill.mq.order-topic}") String source) {
        if (topic.isBlank() || topic.contains(":") || !topic.equals(topic.strip()) || topic.equals(source)) {
            throw new IllegalArgumentException("异常 Topic 必须独立于下单 Topic 且不能带标签或首尾空白");
        }
        this.mq = mq;
        this.topic = topic;
    }

    public enum Reason {
        IDENTITY_CONFLICT, UNIQUE_CONFLICT, STOCK_INSUFFICIENT, MALFORMED
    }

    /** 业务冲突以原订单定位。无法解析的消息只记录来源坐标，避免转发未知载荷。 */
    public record Conflict(Reason reason, OrderCreateMessage order, String sourceId, long occurredAtMillis) {}

    /** 转移已核实的单笔冲突，订单号作为业务键，重复投递按原身份核对。 */
    public void send(OrderCreateMessage order, Reason reason) {
        publish(Long.toString(order.orderId()), new Conflict(reason, order, null, System.currentTimeMillis()));
    }

    /** 记录坏消息的 Broker 坐标和消息 ID，供人工定位。 */
    public void sendMalformed(MessageExt raw) {
        String source = raw.getTopic() + ":" + raw.getBrokerName() + ":" + raw.getQueueId()
                + ":" + raw.getQueueOffset() + ":" + raw.getMsgId();
        publish(source, new Conflict(Reason.MALFORMED, null, source, System.currentTimeMillis()));
    }

    private void publish(String key, Conflict conflict) {
        var message = MessageBuilder.withPayload(conflict).setHeader(RocketMQHeaders.KEYS, key).build();
        var result = mq.syncSend(topic, message);
        if (result == null || result.getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("未确认异常订单转移成功，key=" + key);
        }
    }
}
