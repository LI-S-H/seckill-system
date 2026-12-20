package com.seckill.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderConflictProducer;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.service.OrderTransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.*;

class OrderCreateConsumerFailureTest {
    private final OrderTransactionService transactions = mock(OrderTransactionService.class);
    private final SeckillOrderMapper orders = mock(SeckillOrderMapper.class);
    private final ObjectProvider<OrderTimeoutProducer> timeoutProducers =
            new DefaultListableBeanFactory().getBeanProvider(OrderTimeoutProducer.class);
    private final OrderCreateConsumer consumer = new OrderCreateConsumer(transactions, orders, timeoutProducers,
                new ObjectMapper(), mock(OrderConflictProducer.class));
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

    @Test
    void sameExceptionInstanceDoesNotBlockNextActivity() {
        var failure = new IllegalStateException("同一个依赖异常");
        var second = new OrderCreateMessage(80801, 808, 2);
        var last = new OrderCreateMessage(80901, 809, 3);
        doThrow(failure).when(transactions).createOrder(message);
        doThrow(failure).when(transactions).createOrder(second);

        var error = catchThrowable(() -> consumer.processOrders(List.of(message, second, last)));
        verify(transactions).createOrder(last);
        assertThat(error).isSameAs(failure);
    }
}
