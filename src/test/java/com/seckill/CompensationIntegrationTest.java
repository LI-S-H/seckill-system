package com.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.dto.internal.FailedOrder;
import com.seckill.enums.OrderStatus;
import com.seckill.job.ReconciliationJob;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.consumer.OrderCreateConsumer;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderConflictProducer;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.redis.OrderCompensationRedis;
import com.seckill.redis.RedisKeys;
import com.seckill.service.OrderReconciliationService;
import com.seckill.service.OrderTransactionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 仅在一次性测试库执行。使用真实事务提交和 Redis 脚本，直接调用监听器模拟迟到投递。 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "seckill.reconciliation.enabled=true",
        "seckill.reconciliation.interval-ms=3600000",
        "spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration"
})
@EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
class CompensationIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean StringRedisTemplate redis;
    @Autowired ActivityMapper activities;
    @Autowired SeckillOrderMapper orders;
    @Autowired OrderTransactionService transactions;
    @Autowired ReconciliationJob job;
    @Autowired OrderReconciliationService reconciliation;
    @Autowired OrderCompensationRedis script;
    @Autowired ObjectProvider<OrderTimeoutProducer> timeoutProducers;

    private final long id = ThreadLocalRandom.current().nextLong(1000000, 1000000000);
    private final long orderId = 918000000000000000L + id;
    private final FailedOrder failed = new FailedOrder(new OrderCreateMessage(orderId, id, 7), 100);
    private final String activity = RedisKeys.activity(id);
    private final String buyers = RedisKeys.buyers(id);
    private final String queue = RedisKeys.failed(id);
    private OrderCreateConsumer consumer;

    @BeforeEach
    void prepareReservation() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
        // 只允许任务发现本用例的异常键，避免误扫其他活动。成员扫描和 Lua 仍走真实 Redis。
        doAnswer(invocation -> {
            var cursor = mock(Cursor.class);
            when(cursor.hasNext()).thenReturn(true, false);
            when(cursor.next()).thenReturn(queue);
            return cursor;
        })
                .when(redis).scan(any(ScanOptions.class));
        assertThat(redis.hasKey(activity)).isFalse();
        assertThat(redis.hasKey(buyers)).isFalse();
        assertThat(redis.hasKey(queue)).isFalse();
        jdbc.update("INSERT INTO tb_product(id, name, original_price) VALUES (?, '测试商品', 100)", id);
        jdbc.update("""
                INSERT INTO tb_seckill_activity(id, product_id, title, seckill_price, initial_stock,
                    stock, begin_time, end_time, status)
                VALUES (?, ?, '对账测试', 50, 2, 2, NOW(), NOW() + INTERVAL 1 HOUR, 1)
                """, id, id);
        redis.opsForHash().put(activity, "stock", "1");
        redis.opsForHash().put(buyers, "7", Long.toString(orderId));
        redis.opsForZSet().add(queue, failed.member(), 100);
        consumer = new OrderCreateConsumer(transactions, orders, timeoutProducers,
                new ObjectMapper(), mock(OrderConflictProducer.class));
    }

    @Test
    void lateDeliveryAndDuplicateCompensationDoNotChangeRestoredStock() {
        assertThat(job.runOnce()).isTrue();
        consumer.onMessage(failed.order());
        assertThat(script.execute(failed)).isEqualTo(OrderCompensationRedis.Result.SKIPPED);
        assertState(OrderStatus.FAILED);
    }

    @Test
    void nextScanRestoresReservationAfterFailedOrderWasCommitted() {
        jdbc.update("""
                INSERT INTO tb_seckill_order (id, user_id, activity_id, product_id, amount, status, expire_time)
                VALUES (?, 7, ?, ?, 50, 5, NOW())
                """, orderId, id, id);
        assertThat(job.runOnce()).isTrue();
        assertState(OrderStatus.FAILED);
        assertThat(job.runOnce()).isTrue();
        assertState(OrderStatus.FAILED);
    }

    @Test
    void consumerWinsAfterInitialLookup() {
        consumer.onMessage(failed.order());
        // 批量查询时订单尚不存在，插入时消费事务已提交。
        reconciliation.reconcileOrder(failed, null, activities.selectById(id));
        assertState(OrderStatus.UNPAID);
    }

    @Test
    void concurrentDeliveryAndReconciliationAgreeOnOneOutcome() throws Exception {
        var snapshot = activities.selectById(id);
        var delivery = CompletableFuture.runAsync(() -> consumer.onMessage(failed.order()));
        var compensationTask = CompletableFuture.runAsync(
                () -> reconciliation.reconcileOrder(failed, null, snapshot));
        CompletableFuture.allOf(delivery, compensationTask).get(10, TimeUnit.SECONDS);
        var status = OrderStatus.fromCode(orders.selectById(orderId).getStatus());
        assertThat(status).isIn(OrderStatus.UNPAID, OrderStatus.FAILED);
        assertState(status);
    }

    @Test
    void jobContinuesOtherOrdersWhenOneRecordConflicts() {
        long conflictOrderId = orderId + 2;
        jdbc.update("""
                INSERT INTO tb_seckill_order (id, user_id, activity_id, product_id, amount, status, expire_time)
                VALUES (?, 8, ?, ?, 50, 5, NOW())
                """, conflictOrderId, id, id);
        redis.opsForZSet().add(queue, "7:" + conflictOrderId, 200);
        try {
            assertThat(job.runOnce()).isTrue();

            assertState(OrderStatus.FAILED);
            assertThat(redis.opsForZSet().score(queue, "7:" + conflictOrderId)).isEqualTo(200d);
            assertThat(orders.selectById(conflictOrderId).getStatus()).isEqualTo(OrderStatus.FAILED.getCode());
        } finally {
            redis.opsForZSet().remove(queue, "7:" + conflictOrderId);
            redis.expire(queue, Duration.ZERO);
        }
    }

    @Test
    void changedScoreAndNewBuyerOrderBlockStaleCompensation() {
        redis.opsForZSet().add(queue, failed.member(), 200);
        assertThat(script.execute(failed)).isEqualTo(OrderCompensationRedis.Result.SKIPPED);
        String next = Long.toString(orderId + 1);
        redis.opsForHash().put(buyers, "7", next);
        assertThat(script.execute(new FailedOrder(failed.order(), 200))).isEqualTo(OrderCompensationRedis.Result.REVIEW);
        assertThat(redis.opsForHash().get(activity, "stock")).isEqualTo("1");
        assertThat(redis.opsForHash().get(buyers, "7")).isEqualTo(next);
        assertThat(redis.opsForZSet().score(queue, failed.member())).isEqualTo(200d);
        redis.opsForZSet().remove(queue, failed.member());
    }

    private void assertState(OrderStatus expected) {
        var order = orders.selectById(orderId);
        assertThat(order.getStatus()).isEqualTo(expected.getCode());
        assertThat(order.getAmount()).isEqualTo(50);
        assertThat(order.getProductId()).isEqualTo(id);
        boolean restored = expected == OrderStatus.FAILED;
        assertThat(activities.selectById(id).getStock()).isEqualTo(restored ? 2 : 1);
        assertThat(redis.opsForHash().get(activity, "stock")).isEqualTo(restored ? "2" : "1");
        assertThat(redis.opsForHash().get(buyers, "7")).isEqualTo(restored ? null : Long.toString(orderId));
        assertThat(redis.opsForZSet().score(queue, failed.member())).isNull();
    }
}
