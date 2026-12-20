package com.seckill;

import com.seckill.config.SeckillProperties;
import com.seckill.enums.OrderCancelReason;
import com.seckill.enums.OrderPayResult;
import com.seckill.enums.OrderStatus;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.consumer.OrderReleaseConsumer;
import com.seckill.mq.message.OrderCancelMessage;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.redis.OrderReleaseRedis;
import com.seckill.redis.PendingOrderRedis;
import com.seckill.redis.RedisKeys;
import com.seckill.redis.OrderReservationRedis;
import com.seckill.service.OrderTransactionService;
import com.seckill.service.SeckillOrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** 真实 MySQL 和 Redis。直接调用取消事务与释放监听器，独立验证消息重放，不依赖云端。 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "seckill.reconciliation.enabled=false",
        "spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration"
})
@EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
class OrderLifecycleConcurrencyTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired SeckillOrderMapper orders;
    @Autowired SeckillOrderService orderService;
    @Autowired OrderTransactionService transactions;
    @Autowired ActivityMapper activities;
    @Autowired OrderReleaseRedis release;
    @Autowired SeckillProperties properties;
    @Autowired OrderReservationRedis reservation;
    @Autowired PendingOrderRedis pending;

    private final long activityId = ThreadLocalRandom.current().nextLong(1000000, 1000000000);
    private long orderId;
    private final String activity = RedisKeys.activity(activityId);
    private final String buyers = RedisKeys.buyers(activityId);
    private OrderCancelMessage cancel;
    private OrderReleaseConsumer consumer;

    @BeforeEach
    void prepare() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
        assertThat(redis.hasKey(activity)).isFalse();
        assertThat(redis.hasKey(buyers)).isFalse();
        assertThat(redis.hasKey(RedisKeys.pending(activityId))).isFalse();
        jdbc.update("INSERT INTO tb_product(id, name, original_price) VALUES (?, '并发测试', 100)", activityId);
        jdbc.update("""
                INSERT INTO tb_seckill_activity(id, product_id, title, seckill_price, initial_stock,
                    stock, begin_time, end_time, status)
                VALUES (?, ?, '支付与取消', 50, 100, 100, NOW() - INTERVAL 1 HOUR, NOW() + INTERVAL 1 HOUR, 1)
                """, activityId, activityId);
        long now = System.currentTimeMillis();
        redis.opsForHash().putAll(activity, Map.of("stock", "100", "beginTime", Long.toString(now - 60000),
                "endTime", Long.toString(now + 60000)));
        redis.expire(activity, Duration.ofMinutes(5));
        consumer = new OrderReleaseConsumer(release, activities, properties);
        orderId = buy();
        cancel = new OrderCancelMessage(orderId, activityId, 7, OrderCancelReason.USER);
        assertState(OrderStatus.UNPAID, 99, Long.toString(orderId));
    }

    private long buy() {
        List<?> result = reservation.execute(activityId, 7);
        assertThat(result.getFirst()).isEqualTo(0L);
        long id = Long.parseLong((String) result.get(1));
        var message = new OrderCreateMessage(id, activityId, 7);
        pending.remove(message);
        transactions.createOrder(message);
        return id;
    }

    @Test
    void payAndCancelRaceLeavesSingleOutcome() throws Exception {
        // 两个独立线程分别提交，不能用测试事务包住竞争过程。
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var pay = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return orderService.pay(orderId, 7);
            });
            var cancelResult = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return transactions.cancelOrder(cancel);
            });
            boolean cancelled = cancelResult.get(10, TimeUnit.SECONDS);
            assertThat(pay.get(10, TimeUnit.SECONDS)).isEqualTo(cancelled ? OrderPayResult.CANCELLED : OrderPayResult.PAID);
            var order = orders.selectById(orderId);
            assertThat(order.getPayTime() != null).isEqualTo(!cancelled);
            assertThat(order.getCancelTime() != null).isEqualTo(cancelled);
            if (cancelled) {
                consumer.onMessage(cancel);
                assertState(OrderStatus.CANCELLED, 100, null);
            } else {
                assertState(OrderStatus.PAID, 99, Long.toString(orderId));
            }
        }
    }

    @Test
    void releaseAfterLostAckDoesNotIncrementStockTwice() {
        assertThat(transactions.cancelOrder(cancel)).isTrue();
        consumer.onMessage(cancel);
        assertState(OrderStatus.CANCELLED, 100, null);
        // 模拟 ACK 丢失，同一条消息再次到达，监听器应正常返回。
        consumer.onMessage(cancel);
        assertState(OrderStatus.CANCELLED, 100, null);
    }

    @Test
    void oldReleaseReplayAfterRepurchaseKeepsNewMarkerAndStock() {
        assertThat(transactions.cancelOrder(cancel)).isTrue();
        consumer.onMessage(cancel);
        long newId = buy();
        assertThat(newId).isNotEqualTo(orderId);
        consumer.onMessage(cancel);
        assertState(OrderStatus.CANCELLED, 99, Long.toString(newId));
        assertThat(orders.selectById(newId).getStatus()).isEqualTo(OrderStatus.UNPAID.getCode());
    }

    private void assertState(OrderStatus status, int stock, String marker) {
        assertThat(orders.selectById(orderId).getStatus()).isEqualTo(status.getCode());
        assertThat(activities.selectById(activityId).getStock()).isEqualTo(stock);
        assertThat(redis.opsForHash().get(activity, "stock")).isEqualTo(Integer.toString(stock));
        assertThat(redis.opsForHash().get(buyers, "7")).isEqualTo(marker);
    }
}
