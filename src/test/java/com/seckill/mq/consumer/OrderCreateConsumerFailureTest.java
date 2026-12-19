package com.seckill.mq.consumer;

import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.service.OrderTransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OrderCreateConsumerFailureTest {
    private final OrderTransactionService transactions = mock(OrderTransactionService.class);
    private final SeckillOrderMapper orders = mock(SeckillOrderMapper.class);
    private final ObjectProvider<OrderTimeoutProducer> timeoutProducers =
            new DefaultListableBeanFactory().getBeanProvider(OrderTimeoutProducer.class);
    private final OrderCreateConsumer consumer = new OrderCreateConsumer(transactions, orders, timeoutProducers);
    private final OrderCreateMessage message = new OrderCreateMessage(7701, 707, 1);

    @Test
    void successDoesNotPrecheckOrders() {
        consumer.onMessage(message);
        verify(transactions).createOrder(message);
        verifyNoInteractions(orders);
    }

    @Test
    void transactionFailurePropagatesWithoutDuplicateLookup() {
        var failure = new DataAccessResourceFailureException("模拟数据库连接失败");
        doThrow(failure).when(transactions).createOrder(message);
        assertThatThrownBy(() -> consumer.onMessage(message)).isSameAs(failure);
        verifyNoInteractions(orders);
    }

    @Test
    void lookupFailureMustNotAcknowledgeMessage() {
        var failure = new DataAccessResourceFailureException("模拟订单查询失败");
        doThrow(new DuplicateKeyException("模拟唯一键冲突")).when(transactions).createOrder(message);
        when(orders.findIdentity(message.orderId())).thenThrow(failure);
        assertThatThrownBy(() -> consumer.onMessage(message)).isSameAs(failure);
    }
}
