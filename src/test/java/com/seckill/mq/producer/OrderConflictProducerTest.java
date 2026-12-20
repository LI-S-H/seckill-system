package com.seckill.mq.producer;

import com.seckill.mq.message.OrderCreateMessage;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;

import static com.seckill.mq.producer.OrderConflictProducer.Reason.IDENTITY_CONFLICT;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OrderConflictProducerTest {
    @Test
    void rejectsRoutingBackToOrderTopic() {
        var mq = mock(RocketMQTemplate.class);
        for (String destination : new String[]{"source", "source:tag", " "}) {
            assertThatThrownBy(() -> new OrderConflictProducer(mq, destination, "source"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void onlySendOkConfirmsIsolation() {
        var mq = mock(RocketMQTemplate.class);
        var producer = new OrderConflictProducer(mq, "conflict-test", "source-test");
        var order = new OrderCreateMessage(901, 7, 8);
        var failed = new SendResult();
        failed.setSendStatus(SendStatus.FLUSH_DISK_TIMEOUT);
        var ok = new SendResult();
        ok.setSendStatus(SendStatus.SEND_OK);
        when(mq.syncSend(eq("conflict-test"), any(Message.class))).thenReturn(null, failed, ok);
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> producer.send(order, IDENTITY_CONFLICT))
                    .isInstanceOf(IllegalStateException.class);
        }
        producer.send(order, IDENTITY_CONFLICT);
    }
}
