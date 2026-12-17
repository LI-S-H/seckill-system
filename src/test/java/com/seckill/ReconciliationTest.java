package com.seckill;

import com.seckill.config.SeckillProperties;
import com.seckill.dto.FailedOrder;
import com.seckill.dto.SeckillOrderMessage;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import com.seckill.service.CompensationScript;
import com.seckill.service.FailedOrderHandler;
import com.seckill.service.ReconciliationJob;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ActiveProfiles("test")
@SpringBootTest(properties = {
        "seckill.reconciliation.enabled=true",
        "seckill.reconciliation.interval-ms=3600000",
        "spring.autoconfigure.exclude=org.apache.rocketmq.spring.autoconfigure.RocketMQAutoConfiguration"
})
@EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
class ReconciliationTest {
    @Autowired ReconciliationJob job;
    @Autowired JdbcTemplate jdbc;
    @Autowired RedissonClient redisson;
    @Autowired StringRedisTemplate redis;
    @Autowired CompensationScript compensation;
    @MockitoBean FailedOrderHandler handler;
    @MockitoSpyBean SeckillOrderMapper orders;
    @MockitoSpyBean ActivityMapper activities;

    @Test
    void anotherWorkerSkipsWhenLockIsHeld() throws Exception {
        var lock = redisson.getLock(ReconciliationJob.LOCK_KEY);
        lock.lock();
        try {
            assertThat(CompletableFuture.supplyAsync(job::runOnce).get(5, TimeUnit.SECONDS)).isFalse();
            verifyNoInteractions(handler);
        } finally {
            lock.unlock();
        }
    }

    @Test
    void scansAcrossActivitiesInBoundedBatchesAndSkipsInvalidMembers() {
        String first = SeckillProperties.failedKey(98001);
        String second = SeckillProperties.failedKey(98002);
        assertThat(redis.hasKey(first)).isFalse();
        assertThat(redis.hasKey(second)).isFalse();
        try {
            seed(first, 1, 300);
            seed(second, 301, 501);
            redis.opsForZSet().add(second, "invalid", 1);
            assertThat(job.runOnce()).isTrue();
            assertThat(redisson.getLock(ReconciliationJob.LOCK_KEY).isLocked()).isFalse();
            verify(orders).findForReconciliation(argThat(ids -> ids.size() == 500));
            verify(orders).findForReconciliation(argThat(ids -> ids.size() == 1));
            var records = ArgumentCaptor.forClass(FailedOrder.class);
            verify(handler, times(501)).reconcile(records.capture(), isNull(), isNull());
            verify(activities, times(2)).selectByIds(argThat(ids -> !ids.isEmpty() && ids.size() <= 2));
            assertThat(records.getAllValues()).extracting(item -> item.order().orderId())
                    .doesNotHaveDuplicates().hasSize(501);
            assertThat(redis.opsForZSet().zCard(second)).isEqualTo(202L);
        } finally {
            redis.expire(first, Duration.ZERO);
            redis.expire(second, Duration.ZERO);
        }
    }

    private void seed(String key, int from, int to) {
        Set<TypedTuple<String>> members = new HashSet<>();
        for (int i = from; i <= to; i++) {
            members.add(TypedTuple.of("7:" + (90000000L + i), 100d));
        }
        redis.opsForZSet().add(key, members);
        redis.expire(key, Duration.ofMinutes(2));
    }

    @Test
    void compensationNeverRecreatesMissingKeys() {
        var record = new FailedOrder(new SeckillOrderMessage(42, 98003, 7), 100);
        assertThat(compensation.execute(record)).isNotEqualTo(CompensationScript.Result.RESTORED);
        assertThat(redis.hasKey(SeckillProperties.activityKey(98003))).isFalse();
        assertThat(redis.hasKey(SeckillProperties.failedKey(98003))).isFalse();
    }

    @Test
    void clearsOnlyTheScannedVersion() {
        String key = SeckillProperties.failedKey(98004);
        var order = new SeckillOrderMessage(42, 98004, 7);
        assertThat(redis.hasKey(key)).isFalse();
        try {
            redis.opsForZSet().add(key, "7:42", 200);
            assertThat(compensation.clearConfirmed(new FailedOrder(order, 100))).isFalse();
            assertThat(redis.opsForZSet().score(key, "7:42")).isEqualTo(200d);
            assertThat(compensation.clearConfirmed(new FailedOrder(order, 200))).isTrue();
            assertThat(compensation.clearConfirmed(new FailedOrder(order, 200))).isFalse();
        } finally {
            redis.expire(key, Duration.ZERO);
        }
    }

    @Test
    @Transactional
    void matchesByIdAndContinuesAfterOneOrderFails() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
        jdbc.update("""
                INSERT INTO tb_seckill_order (id,user_id,activity_id,product_id,amount,status,expire_time)
                VALUES (93001,7,98005,93,100,5,NOW())
                """);
        String key = SeckillProperties.failedKey(98005);
        assertThat(redis.hasKey(key)).isFalse();
        try {
            redis.opsForZSet().add(key, "7:93001", 100);
            redis.opsForZSet().add(key, "8:93002", 200);
            doThrow(new IllegalStateException("模拟单笔异常")).when(handler).reconcile(any(), any(), any());
            assertThat(job.runOnce()).isTrue();
            verify(handler).reconcile(argThat(f -> f.order().orderId() == 93001),
                    argThat(o -> o != null && o.getId() == 93001 && o.getStatus() == 5), isNull());
            verify(handler).reconcile(argThat(f -> f.order().orderId() == 93002), isNull(), isNull());
            assertThat(redis.opsForZSet().zCard(key)).isEqualTo(2L);
        } finally {
            redis.expire(key, Duration.ZERO);
        }
    }
}
