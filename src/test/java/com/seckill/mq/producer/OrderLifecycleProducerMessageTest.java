package com.seckill.mq.producer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.enums.OrderCancelReason;
import com.seckill.mq.message.OrderCancelMessage;
import com.seckill.mq.message.OrderTimeoutMessage;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class OrderLifecycleProducerMessageTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void cancelMessageUsesOriginalOrderIdAsBusinessKeyAndTextPayload() throws Exception {
        var order = new OrderCancelMessage(9007199254740993L, 1001, 2001, OrderCancelReason.USER);
        var message = OrderCancelProducer.buildMessage(order);
        assertThat(message.getHeaders().get(RocketMQHeaders.KEYS)).isEqualTo("9007199254740993");
        String body = new String(json.writeValueAsBytes(message.getPayload()), StandardCharsets.UTF_8);
        var tree = json.readTree(body);
        assertThat(tree.get("orderId").isTextual()).isTrue();
        assertThat(json.readValue(body, OrderCancelMessage.class)).isEqualTo(order);
    }

    @Test
    void timeoutMessageUsesOriginalOrderIdAsBusinessKeyAndTextPayload() throws Exception {
        var message = OrderTimeoutProducer.buildMessage(new OrderTimeoutMessage(9007199254740993L));
        assertThat(message.getHeaders().get(RocketMQHeaders.KEYS)).isEqualTo("9007199254740993");
        String body = new String(json.writeValueAsBytes(message.getPayload()), StandardCharsets.UTF_8);
        var tree = json.readTree(body);
        assertThat(tree.get("orderId").isTextual()).isTrue();
        assertThat(json.readValue(body, OrderTimeoutMessage.class)).isEqualTo(new OrderTimeoutMessage(9007199254740993L));
    }
}
