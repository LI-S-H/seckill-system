package com.seckill;

import com.seckill.mq.message.SeckillOrderMessage;
import com.seckill.exception.StockInsufficientException;
import com.seckill.service.OrderTransactionService;
import com.seckill.service.SeckillOrderService;
import com.seckill.enums.OrderCancelReason;
import com.seckill.enums.OrderCancelResult;
import com.seckill.enums.OrderPayResult;
import com.seckill.mq.message.OrderCancelMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 工作线程通过 Spring 代理独立提交事务，仅在一次性测试库中运行。
 * 使用项目建表脚本初始化空库 seckill_order_test，设置 SPRING_DATASOURCE_URL
 * 和 SECKILL_ORDER_TEST=true 后执行 mvn test。每次运行需使用新的空库。
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
class OrderTransactionTest {
    @Autowired OrderTransactionService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired SeckillOrderService ordersService;

    @Test
    void databaseDeadlineSeparatesPaymentAndTimeout() throws Exception {
        runCase(107, 2, 1, i -> new SeckillOrderMessage(70001, 107, 17), 1, 0);
        assertThat(ordersService.cancel(70001, null, OrderCancelReason.TIMEOUT)).isEqualTo(OrderCancelResult.NOT_DUE);
        assertThat(ordersService.pay(70001, 18)).isEqualTo(OrderPayResult.NOT_FOUND);
        assertThat(ordersService.pay(70001, 17)).isEqualTo(OrderPayResult.PAID);
        assertThat(ordersService.pay(70001, 17)).isEqualTo(OrderPayResult.ALREADY_PAID);

        service.createOrder(new SeckillOrderMessage(70002, 107, 18));
        jdbc.update("UPDATE tb_seckill_order SET expire_time=NOW() WHERE id=70002");
        assertThat(ordersService.pay(70002, 18)).isEqualTo(OrderPayResult.EXPIRED);
        var timeout = new OrderCancelMessage(70002, 107, 18, OrderCancelReason.TIMEOUT);
        assertThat(service.cancelOrder(timeout)).isTrue();
        assertThat(service.cancelOrder(timeout)).isFalse();
        assertThat(ordersService.pay(70002, 18)).isEqualTo(OrderPayResult.CANCELLED);
        assertThat(jdbc.queryForObject("SELECT stock FROM tb_seckill_activity WHERE id=107", Integer.class)).isOne();
    }

    @Test
    void rejectedStockRestoreRollsBackCancellation() throws Exception {
        runCase(108, 1, 1, i -> new SeckillOrderMessage(80001, 108, 18), 1, 0);
        jdbc.update("UPDATE tb_seckill_activity SET stock=initial_stock WHERE id=108");
        var cancel = new OrderCancelMessage(80001, 108, 18, OrderCancelReason.USER);
        assertThatThrownBy(() -> service.cancelOrder(cancel))
                .isInstanceOf(OrderTransactionService.RestoreRejectedException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM tb_seckill_order WHERE id=80001", Integer.class)).isOne();
    }

    private enum Outcome { CREATED, DUPLICATE, SOLD_OUT }

    @Test
    void cancelledOrdersKeepHistoryAndReleaseOnlyThePurchaseLimit() throws Exception {
        runCase(106, 3, 1, i -> new SeckillOrderMessage(6001, 106, 16), 1, 0);
        // 仅验证资格约束，暂不模拟取消时的库存返还。
        for (long id = 6001; id <= 6002; id++) {
            assertThat(jdbc.update("UPDATE tb_seckill_order SET status=4 WHERE id=?", id)).isOne();
            service.createOrder(new SeckillOrderMessage(id + 1, 106, 16));
        }
        assertThat(jdbc.update("UPDATE tb_seckill_order SET status=2 WHERE id=6003")).isOne();
        assertThatThrownBy(() -> service.createOrder(new SeckillOrderMessage(6004, 106, 16)))
                .isInstanceOf(DuplicateKeyException.class);
        assertThat(jdbc.queryForList("SELECT status FROM tb_seckill_order WHERE activity_id=106 ORDER BY id",
                Integer.class)).containsExactly(4, 4, 2);
    }

    @Test
    void zeroStockRollsBackInsertedOrder() throws Exception {
        runCase(101, 0, 1, i -> new SeckillOrderMessage(1001, 101, 11), 0, 0);
    }

    @Test
    void sameMessageOnlyConsumesOneUnit() throws Exception {
        runCase(102, 10, 100, i -> new SeckillOrderMessage(2001, 102, 12), 1, 99);
    }

    @Test
    void distinctUsersCompeteForTenUnits() throws Exception {
        runCase(103, 10, 100, i -> new SeckillOrderMessage(3001 + i, 103, 100 + i), 10, 0);
    }

    @Test
    void multipleOrdersForOneUserOnlyConsumeOneUnit() throws Exception {
        runCase(104, 10, 100, i -> new SeckillOrderMessage(4001 + i, 104, 14), 1, 99);
    }

    @Test
    void previouslyAcceptedMessageCanArriveAfterEnd() throws Exception {
        runCase(105, 1, 1, i -> new SeckillOrderMessage(5001, 105, 15), 1, 0);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(id) FROM tb_seckill_order
                WHERE id=5001 AND user_id=15 AND activity_id=105 AND product_id=105
                  AND amount=9900 AND status=1
                  AND TIMESTAMPDIFF(SECOND, create_time, expire_time) = 1200
                """, Integer.class)).isEqualTo(1);
    }

    private void runCase(long activity, int stock, int requests, IntFunction<SeckillOrderMessage> message,
                         int expectedCreated, int expectedDuplicates) throws Exception {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
        jdbc.update("INSERT INTO tb_product(id, name, original_price) VALUES (?, '测试商品', 19900)", activity);
        jdbc.update("""
                INSERT INTO tb_seckill_activity(id, product_id, title, seckill_price, initial_stock,
                    stock, begin_time, end_time, status)
                VALUES (?, ?, '并发场次', 9900, ?, ?, NOW() - INTERVAL 2 DAY,
                        TIMESTAMPADD(HOUR, ?, NOW()), 1)
                """, activity, activity, Math.max(1, stock), stock, activity == 105 ? -1 : 1);

        List<Outcome> outcomes = race(requests, message);
        long created = outcomes.stream().filter(o -> o == Outcome.CREATED).count();
        long duplicate = outcomes.stream().filter(o -> o == Outcome.DUPLICATE).count();
        int remaining = jdbc.queryForObject("SELECT stock FROM tb_seckill_activity WHERE id=?", Integer.class, activity);
        int orders = jdbc.queryForObject("SELECT COUNT(id) FROM tb_seckill_order WHERE activity_id=?", Integer.class, activity);
        System.out.printf("activity=%d created=%d duplicate=%d soldOut=%d remaining=%d orders=%d%n",
                activity, created, duplicate, requests - created - duplicate, remaining, orders);
        assertThat(created).isEqualTo(expectedCreated);
        assertThat(duplicate).isEqualTo(expectedDuplicates);
        assertThat(remaining).isEqualTo(stock - expectedCreated);
        assertThat(orders).isEqualTo(expectedCreated);
    }

    /** 同时放行所有任务。只统计预期业务异常，死锁、超时和其他错误均使测试失败。 */
    private List<Outcome> race(int count, IntFunction<SeckillOrderMessage> message) throws Exception {
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Outcome>> tasks = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < count; i++) {
                var input = message.apply(i);
                tasks.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(15, TimeUnit.SECONDS);
                    try {
                        service.createOrder(input);
                        return Outcome.CREATED;
                    } catch (DuplicateKeyException e) {
                        return Outcome.DUPLICATE;
                    } catch (StockInsufficientException e) {
                        return Outcome.SOLD_OUT;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<Outcome> results = new ArrayList<>();
            for (var task : tasks) {
                results.add(task.get(40, TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
