package com.seckill.mq.consumer;

import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.exception.StockInsufficientException;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.service.OrderTransactionService;
import org.springframework.beans.factory.ObjectProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 直接调用监听方法，保留真实 Spring 事务边界。仅在新建的一次性订单测试库运行。 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "seckill.mq.consumer-enabled=false",
        "spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration"
})
@EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
class OrderCreateConsumerDatabaseTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired OrderTransactionService transactions;
    @Autowired SeckillOrderMapper orders;
    @Autowired ObjectProvider<OrderTimeoutProducer> timeoutProducers;
    private OrderCreateConsumer consumer;

    @BeforeEach
    void setUp() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
        consumer = new OrderCreateConsumer(transactions, orders, timeoutProducers);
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
    void unrelatedPrimaryAndActiveOrderConflictsPropagate() {
        prepareActivity(708);
        consumer.onMessage(new OrderCreateMessage(7801, 708, 1));
        assertThatThrownBy(() -> consumer.onMessage(new OrderCreateMessage(7802, 708, 1)))
                .isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> consumer.onMessage(new OrderCreateMessage(7801, 708, 2)))
                .isInstanceOf(DuplicateKeyException.class);
        assertState(708, 1, 1);
    }

    @Test
    void insufficientStockRollsBackInsertAndPropagates() {
        prepareActivity(709);
        consumer.onMessage(new OrderCreateMessage(7901, 709, 1));
        consumer.onMessage(new OrderCreateMessage(7902, 709, 2));
        assertThatThrownBy(() -> consumer.onMessage(new OrderCreateMessage(7903, 709, 3)))
                .isInstanceOf(StockInsufficientException.class);
        assertThat(orders.findIdentity(7903)).isEmpty();
        assertState(709, 0, 2);
    }
}
