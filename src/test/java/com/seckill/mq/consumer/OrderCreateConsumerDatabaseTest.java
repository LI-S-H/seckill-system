package com.seckill.mq.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderConflictProducer;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.service.OrderTransactionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.seckill.mq.producer.OrderConflictProducer.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;

/** 直接调用监听方法，保留真实 Spring 事务边界。仅在新建的一次性订单测试库运行。 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "seckill.mq.consumer-enabled=false",
        "spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration"
})
@EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
class OrderCreateConsumerDatabaseTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired ActivityMapper activities;

    @Test
    void batchSqlChecksIdentityAndNeverOverdraws() {
        prepareActivity(716);
        var terms = activities.findOrderTerms(716);
        var first = new OrderCreateMessage(71601, 716, 1);
        var second = new OrderCreateMessage(71602, 716, 2);
        var expiry = terms.databaseTime().plusMinutes(20);
        assertThat(orders.insertOrders(List.of(first, second), terms, expiry)).isEqualTo(2);
        assertThat(orders.findIdentities(Set.of(71601L, 71602L, 71603L)))
                .containsExactlyInAnyOrder(first, second);
        assertThat(activities.deductBatch(716, 3)).isZero();
        assertThat(activities.deductBatch(716, -1)).isZero();
        assertThat(activities.deductBatch(716, 2)).isOne();
        assertThatThrownBy(() -> orders.insertOrders(
                List.of(new OrderCreateMessage(71603, 716, 3), second), terms, expiry))
                .isInstanceOf(DuplicateKeyException.class);
        assertState(716, 0, 2);
    }

    @Autowired OrderTransactionService transactions;
    @Autowired SeckillOrderMapper orders;
    @Autowired ObjectProvider<OrderTimeoutProducer> timeoutProducers;
    private OrderCreateConsumer consumer;
    private final OrderConflictProducer conflicts = mock(OrderConflictProducer.class);

    @BeforeEach
    void setUp() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
        consumer = new OrderCreateConsumer(transactions, orders, timeoutProducers,
                new ObjectMapper(), conflicts);
    }

    private void prepareActivity(long id) {
        jdbc.update("INSERT INTO tb_product(id, name, original_price) VALUES (?, '测试商品', 100)", id);
        jdbc.update("""
                INSERT INTO tb_seckill_activity(id, product_id, title, seckill_price, initial_stock,
                    stock, begin_time, end_time, status)
                VALUES (?, ?, '已结束场次', 50, 2, 2, NOW() - INTERVAL 2 DAY, NOW() - INTERVAL 1 DAY, 1)
                """, id, id);
    }

    private void assertState(long id, int stock, int count) {
        assertThat(jdbc.queryForObject("SELECT stock FROM tb_seckill_activity WHERE id=?",
                Integer.class, id)).isEqualTo(stock);
        assertThat(jdbc.queryForObject("SELECT COUNT(id) FROM tb_seckill_order WHERE activity_id=?",
                Integer.class, id)).isEqualTo(count);
    }

    @Test
    void replayAfterCommitAndAfterRepurchaseDoesNotDeductAgain() {
        prepareActivity(707);
        var original = new OrderCreateMessage(7701, 707, 1);
        consumer.onMessage(original);
        consumer.onMessage(original);
        assertState(707, 1, 1);
        // 只模拟资格释放，不模拟另一个业务流程中的库存返还。
        assertThat(jdbc.update("UPDATE tb_seckill_order SET status=4 WHERE id=?", original.orderId())).isOne();
        consumer.onMessage(new OrderCreateMessage(7702, 707, 1));
        consumer.onMessage(original);
        assertState(707, 0, 2);
    }

    @Test
    void unrelatedPrimaryAndActiveOrderConflictsAreIsolated() {
        prepareActivity(708);
        consumer.onMessage(new OrderCreateMessage(7801, 708, 1));
        var active = new OrderCreateMessage(7802, 708, 1);
        var identity = new OrderCreateMessage(7801, 708, 2);
        consumer.onMessage(active);
        consumer.onMessage(identity);
        verify(conflicts).send(active, UNIQUE_CONFLICT);
        verify(conflicts).send(identity, IDENTITY_CONFLICT);
        assertState(708, 1, 1);
    }

    @Test
    void insufficientStockRollsBackInsertBeforeIsolation() {
        prepareActivity(709);
        consumer.onMessage(new OrderCreateMessage(7901, 709, 1));
        consumer.onMessage(new OrderCreateMessage(7902, 709, 2));
        var excess = new OrderCreateMessage(7903, 709, 3);
        consumer.onMessage(excess);
        verify(conflicts).send(excess, STOCK_INSUFFICIENT);
        assertThat(orders.findIdentity(7903)).isEmpty();
        assertState(709, 0, 2);
    }

    @Test
    void groupsDeduplicateAndReplayWithoutDeductingTwice() {
        prepareActivity(801);
        prepareActivity(802);
        var first = new OrderCreateMessage(80101, 801, 1);
        var second = new OrderCreateMessage(80102, 801, 2);
        var other = new OrderCreateMessage(80201, 802, 1);
        var batch = List.of(first, other, first, second);

        consumer.processOrders(batch);
        consumer.processOrders(batch);

        assertState(801, 0, 2);
        assertState(802, 1, 1);
        verifyNoInteractions(conflicts);
    }

    @Test
    void insufficientBatchRollsBackBeforeSingleOrderFallback() {
        prepareActivity(803);
        var excess = new OrderCreateMessage(80303, 803, 3);
        consumer.processOrders(List.of(new OrderCreateMessage(80301, 803, 1),
                new OrderCreateMessage(80302, 803, 2), excess));

        assertState(803, 0, 2);
        verify(conflicts).send(excess, STOCK_INSUFFICIENT);
        assertThat(orders.findIdentity(excess.orderId())).isEmpty();
    }

    @Test
    void eightConcurrentReplaysCommitOnlyOneBatch() throws Exception {
        prepareActivity(804);
        var batch = List.of(new OrderCreateMessage(80401, 804, 1), new OrderCreateMessage(80402, 804, 2));
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var tasks = IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> {
                start.await();
                consumer.processOrders(batch);
                return null;
            })).toList();
            start.countDown();
            for (var task : tasks) {
                task.get(20, TimeUnit.SECONDS);
            }
        }
        assertState(804, 0, 2);
        verifyNoInteractions(conflicts);
    }

    @Test
    void reinsertOnlyMissingOrdersAfterDuplicate() {
        prepareActivity(805);
        jdbc.update("UPDATE tb_seckill_activity SET initial_stock=3, stock=3 WHERE id=805");
        var existing = new OrderCreateMessage(80501, 805, 1);
        consumer.onMessage(existing);
        consumer.processOrders(List.of(existing, new OrderCreateMessage(80502, 805, 2),
                new OrderCreateMessage(80503, 805, 3)));

        assertState(805, 0, 3);
        verifyNoInteractions(conflicts);
    }

    @Test
    void preservesTransferFailureWhenFallbackSucceeds() {
        prepareActivity(806);
        consumer.onMessage(new OrderCreateMessage(80601, 806, 1));
        var conflict = new OrderCreateMessage(80601, 806, 7);
        var normal = new OrderCreateMessage(80602, 806, 2);
        var excess = new OrderCreateMessage(80603, 806, 3);
        var failure = new IllegalStateException("身份冲突转移失败");
        doThrow(failure).when(conflicts).send(conflict, IDENTITY_CONFLICT);

        // 剩余两单只够扣一件，逐条降级完成后应保留之前的转移异常。
        var error = catchThrowable(() -> consumer.processOrders(List.of(conflict, normal, excess)));
        assertState(806, 0, 2);
        verify(conflicts).send(excess, STOCK_INSUFFICIENT);
        assertThat(error).isSameAs(failure);
    }
}
