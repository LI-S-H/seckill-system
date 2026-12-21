package com.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.enums.OrderCancelReason;
import com.seckill.mq.message.OrderCancelMessage;
import com.seckill.mq.message.OrderTimeoutMessage;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderLifecycleMessageTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void cancelMessageKeepsOrderIdAsStringAndExpectedFields() throws Exception {
        var message = new OrderCancelMessage(900001L, 1001L, 2001L, OrderCancelReason.TIMEOUT);
        var tree = json.readTree(json.writeValueAsBytes(message));
        assertThat(tree.size()).isEqualTo(4);
        assertThat(tree.get("orderId").isTextual()).isTrue();
        assertThat(tree.get("orderId").asText()).isEqualTo("900001");
        assertThat(tree.get("reason").asText()).isEqualTo("TIMEOUT");
        assertThat(json.readValue(json.writeValueAsBytes(message), OrderCancelMessage.class)).isEqualTo(message);
    }

    @Test
    void timeoutMessageContainsStringOrderIds() throws Exception {
        var tree = json.readTree(json.writeValueAsBytes(new OrderTimeoutMessage(List.of(900001L))));
        assertThat(tree.size()).isEqualTo(1);
        assertThat(tree.get("orderIds").get(0).isTextual()).isTrue();
        assertThat(tree.get("orderIds").get(0).asText()).isEqualTo("900001");
    }

    @Test
    void parsesRocketByteArrayPayloadAndRejectsBadPayload() throws Exception {
        var message = new OrderCancelMessage(900001L, 1001L, 2001L, OrderCancelReason.USER);
        Message<byte[]> rocketMessage = MessageBuilder
                .withPayload(json.writeValueAsBytes(message)).build();
        assertThat(OrderCancelMessage.parse(rocketMessage, json)).isEqualTo(message);

        Message<String> textMessage = MessageBuilder
                .withPayload(json.writeValueAsString(message)).build();
        assertThat(OrderCancelMessage.parse(textMessage, json)).isEqualTo(message);

        Message<byte[]> bad = MessageBuilder
                .withPayload("not-json".getBytes(StandardCharsets.UTF_8)).build();
        assertThatThrownBy(() -> OrderCancelMessage.parse(bad, json))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("无法解析");
    }

    @Test
    void messagesRejectInvalidIdentity() {
        assertThatThrownBy(() -> new OrderCancelMessage(0, 1001, 2001, OrderCancelReason.USER))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OrderCancelMessage(900001, 1001, 2001, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OrderTimeoutMessage(List.of(0L)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsEmptyOrDuplicateIdsAndFreezesSubmittedIds() {
        assertThatThrownBy(() -> new OrderTimeoutMessage(List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OrderTimeoutMessage(List.of(1L, 1L))).isInstanceOf(IllegalArgumentException.class);
        var ids = new java.util.ArrayList<>(List.of(1L, 2L));
        var message = new OrderTimeoutMessage(ids);
        ids.clear();
        assertThat(message.orderIds()).containsExactly(1L, 2L);
    }
}
