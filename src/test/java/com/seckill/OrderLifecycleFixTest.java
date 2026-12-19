package com.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.config.OrderProperties;
import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderCancelReason;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.consumer.OrderConsumer;
import com.seckill.mq.consumer.OrderReleaseConsumer;
import com.seckill.mq.message.OrderCancelMessage;
import com.seckill.mq.message.OrderTimeoutMessage;
import com.seckill.mq.message.SeckillOrderMessage;
import com.seckill.mq.producer.OrderCancelTransactionListener;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.redis.OrderReleaseRedis;
import com.seckill.service.OrderTransactionService;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OrderLifecycleFixTest {
    private final SeckillOrderMapper orders = mock(SeckillOrderMapper.class);
    private final ActivityMapper activities = mock(ActivityMapper.class);
    private final OrderCancelMessage cancel = new OrderCancelMessage(101, 22, 33, OrderCancelReason.USER);

    @ParameterizedTest
    @ValueSource(ints = {0, 15, 19})
    void submitsEvenWhenLevelNeedsFallback(int level) {
        var mq = mock(RocketMQTemplate.class);
        var producer = new OrderTimeoutProducer(mq, orders, mock(OrderProperties.class));
        ReflectionTestUtils.setField(producer, "topic", "test");
        ReflectionTestUtils.setField(producer, "delayLevel", level);
        var order = new SeckillOrder();
        order.setStatus(1);
        when(orders.selectById(101L)).thenReturn(order);
        producer.send(new OrderTimeoutMessage(101));
        verify(mq).asyncSend(eq("test"), any(Message.class), any(SendCallback.class), eq(3000L), eq(15));
    }

    @Test
    void reminderFailureCannotFailOrderConsumption() {
        var factory = new DefaultListableBeanFactory();
        var producer = mock(OrderTimeoutProducer.class);
        factory.registerSingleton("reminder", producer);
        var tx = mock(OrderTransactionService.class);
        var consumer = new OrderConsumer(tx, orders, factory.getBeanProvider(OrderTimeoutProducer.class));
        doThrow(new IllegalStateException("提醒异常")).when(producer).send(any());
        var message = new SeckillOrderMessage(101, 22, 33);
        consumer.onMessage(message);
        verify(tx).createOrder(message);
        verify(producer).send(any());
    }

    @Test
    void missingMarkerIsAcknowledgedButBrokenCacheStillRetries() {
        var redis = mock(OrderReleaseRedis.class);
        var consumer = new OrderReleaseConsumer(redis, activities, null);
        when(redis.release(cancel)).thenReturn(OrderReleaseRedis.Result.MARKER_MISSING, OrderReleaseRedis.Result.REVIEW);
        consumer.onMessage(cancel);
        assertThatThrownBy(() -> consumer.onMessage(cancel))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void distinguishesRejectedRestoreFromUncertainDatabaseFailure() {
        var tx = new OrderTransactionService(activities, orders, mock(OrderProperties.class));
        var listener = new OrderCancelTransactionListener(tx, orders, new ObjectMapper());
        var message = MessageBuilder.withPayload(cancel).build();
        when(orders.cancelUnpaid(101, 33, 22, false)).thenReturn(1);
        when(activities.restoreStock(22)).thenReturn(0).thenThrow(new IllegalStateException("连接异常"));
        assertThat(listener.executeLocalTransaction(message, null)).isEqualTo(RocketMQLocalTransactionState.ROLLBACK);
        assertThat(listener.executeLocalTransaction(message, null)).isEqualTo(RocketMQLocalTransactionState.UNKNOWN);
    }
}
