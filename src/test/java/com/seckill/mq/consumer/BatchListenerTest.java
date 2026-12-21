package com.seckill.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderConflictProducer;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.service.OrderTransactionService;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class BatchListenerTest {
    private final ObjectMapper json = new ObjectMapper();
    private final OrderConflictProducer conflicts = mock(OrderConflictProducer.class);
    private final OrderCreateConsumer consumer = spy(new OrderCreateConsumer(mock(OrderTransactionService.class),
            mock(SeckillOrderMapper.class), new DefaultListableBeanFactory().getBeanProvider(OrderTimeoutProducer.class),
            json, conflicts));

    @Test
    void rejectsNegativePullInterval() {
        var client = new DefaultMQPushConsumer("invalid-interval");
        ReflectionTestUtils.setField(consumer, "pullIntervalMs", -1L);
        assertThatThrownBy(() -> consumer.prepareStart(client))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pull-interval-ms");
    }

    private MessageListenerConcurrently register() {
        var client = new DefaultMQPushConsumer("local-test");
        ReflectionTestUtils.setField(consumer, "pullSize", 32);
        ReflectionTestUtils.setField(consumer, "batchSize", 20);
        consumer.prepareStart(client);
        assertThat(client.getPullBatchSize()).isEqualTo(32);
        assertThat(client.getConsumeMessageBatchMaxSize()).isEqualTo(20);
        return (MessageListenerConcurrently) client.getMessageListener();
    }

    @Test
    void passesWholeListWithLargeIdsAndRetriesOnFailure() throws Exception {
        var listener = register();
        var first = new OrderCreateMessage(131193053116366849L, 4, 5);
        var second = new OrderCreateMessage(131193053116366850L, 4, 6);
        var a = new MessageExt();
        var b = new MessageExt();
        a.setBody(json.writeValueAsBytes(first));
        b.setBody(json.writeValueAsBytes(second));
        doNothing().doThrow(new IllegalStateException("模拟事务失败")).when(consumer)
                .processOrders(List.of(first, second));
        assertThat(listener.consumeMessage(List.of(a, b), null)).isEqualTo(CONSUME_SUCCESS);
        assertThat(listener.consumeMessage(List.of(a, b), null)).isEqualTo(RECONSUME_LATER);
        verify(consumer, times(2)).processOrders(List.of(first, second));
    }

    @Test
    void malformedMessageDoesNotBlockValidMessageEvenWhenIsolationFails() throws Exception {
        var listener = register();
        var bad = new MessageExt();
        bad.setBody(new byte[]{123});
        var good = new MessageExt();
        var order = new OrderCreateMessage(1, 2, 3);
        good.setBody(json.writeValueAsBytes(order));
        doThrow(new IllegalStateException("模拟转移失败")).doNothing().when(conflicts).sendMalformed(bad);
        doNothing().when(consumer).processOrders(List.of(order));
        assertThat(listener.consumeMessage(List.of(bad, good), null)).isEqualTo(RECONSUME_LATER);
        assertThat(listener.consumeMessage(List.of(bad, good), null)).isEqualTo(CONSUME_SUCCESS);
        verify(consumer, times(2)).processOrders(List.of(order));
    }
}
