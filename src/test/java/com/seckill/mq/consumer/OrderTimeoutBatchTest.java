package com.seckill.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.enums.OrderCancelReason;
import com.seckill.enums.OrderCancelResult;
import com.seckill.exception.StockInsufficientException;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.message.OrderTimeoutMessage;
import com.seckill.mq.producer.OrderConflictProducer;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.service.OrderTransactionService;
import com.seckill.service.SeckillOrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OrderTimeoutBatchTest {
    private final OrderTimeoutProducer reminders = mock(OrderTimeoutProducer.class);
    private final OrderTransactionService tx = mock(OrderTransactionService.class);
    private final SeckillOrderMapper orders = mock(SeckillOrderMapper.class);
    private final OrderCreateMessage a = new OrderCreateMessage(101, 1, 11);
    private final OrderCreateMessage b = new OrderCreateMessage(102, 1, 12);
    private final OrderCreateMessage c = new OrderCreateMessage(103, 1, 13);
    private final OrderCreateConsumer consumer;

    OrderTimeoutBatchTest() {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("reminders", reminders);
        consumer = new OrderCreateConsumer(tx, orders, beans.getBeanProvider(OrderTimeoutProducer.class),
                new ObjectMapper(), mock(OrderConflictProducer.class));
    }

    @Test
    void sendsOneReminderPerActivityAfterCommit() {
        var other = new OrderCreateMessage(104, 2, 11);
        consumer.processOrders(List.of(a, other, a, b));
        var sequence = inOrder(tx, reminders);
        sequence.verify(tx).createOrders(List.of(a, b));
        sequence.verify(reminders).send(new OrderTimeoutMessage(List.of(101L, 102L)));
        sequence.verify(tx).createOrder(other);
        sequence.verify(reminders).send(new OrderTimeoutMessage(List.of(104L)));
        verifyNoMoreInteractions(reminders);
    }

    @Test
    void retryOnlyIncludesNewOrders() {
        doThrow(new DuplicateKeyException("重复")).when(tx).createOrders(List.of(a, b, c));
        when(orders.findIdentities(any())).thenReturn(List.of(a));
        consumer.processOrders(List.of(a, b, c));
        verify(tx).createOrders(List.of(b, c));
        verify(reminders).send(new OrderTimeoutMessage(List.of(102L, 103L)));
        verifyNoMoreInteractions(reminders);
    }

    @Test
    void skipsEntirelyRepeatedBatch() {
        doThrow(new DuplicateKeyException("重复")).when(tx).createOrders(any());
        when(orders.findIdentities(any())).thenReturn(List.of(a, b));
        consumer.processOrders(List.of(a, b));
        verifyNoInteractions(reminders);
    }

    @Test
    void sendsCommittedSubsetEvenWhenFallbackNeedsRetry() {
        doThrow(new StockInsufficientException(1)).when(tx).createOrders(any());
        var failure = new IllegalStateException("连接中断");
        doThrow(failure).when(tx).createOrder(b);
        assertThatThrownBy(() -> consumer.processOrders(List.of(a, b, c))).isSameAs(failure);
        verify(reminders).send(new OrderTimeoutMessage(List.of(101L, 103L)));
        verifyNoMoreInteractions(reminders);
    }

    @Test
    void cancelsRemainingOrdersAndAcknowledgesDespiteIndividualFailures() {
        var service = mock(SeckillOrderService.class);
        var reason = OrderCancelReason.TIMEOUT;
        when(service.cancel(101L, null, reason)).thenReturn(OrderCancelResult.UNAVAILABLE);
        when(service.cancel(102L, null, reason)).thenThrow(new IllegalStateException("连接失败"));
        when(service.cancel(103L, null, reason)).thenReturn(OrderCancelResult.UNKNOWN);
        when(service.cancel(104L, null, reason)).thenReturn(OrderCancelResult.PAID);
        when(service.cancel(105L, null, reason)).thenReturn(OrderCancelResult.CANCELLED);
        var ids = List.of(101L, 102L, 103L, 104L, 105L);
        new OrderTimeoutConsumer(service).onMessage(new OrderTimeoutMessage(ids));
        for (long id : ids) {
            verify(service).cancel(id, null, reason);
        }
        verifyNoMoreInteractions(service);
    }
}
