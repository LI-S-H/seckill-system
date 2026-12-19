package com.seckill;

import com.seckill.dto.internal.FailedOrder;
import com.seckill.job.ReconciliationJob;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.redis.OrderCompensationRedis;
import com.seckill.redis.RedisKeys;
import com.seckill.service.OrderReconciliationService;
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

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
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
    @Autowired RedissonClient redisson;
    @Autowired StringRedisTemplate redis;
    @Autowired OrderCompensationRedis compensation;
    @MockitoBean OrderReconciliationService reconciliation;

    @Test
    void anotherWorkerSkipsWhenLockIsHeld() throws Exception {
        var lock = redisson.getLock(RedisKeys.RECONCILIATION_LOCK);
        lock.lock();
        try {
            assertThat(CompletableFuture.supplyAsync(job::runOnce).get(5, TimeUnit.SECONDS)).isFalse();
            verifyNoInteractions(reconciliation);
        } finally {
            lock.unlock();
        }
    }

    @Test
    void scansAcrossActivitiesInBoundedBatchesAndSkipsInvalidMembers() {
        String first = RedisKeys.failed(98001);
        String second = RedisKeys.failed(98002);
        assertThat(redis.hasKey(first)).isFalse();
        assertThat(redis.hasKey(second)).isFalse();
        try {
            seed(first, 1, 300);
            seed(second, 301, 501);
            redis.opsForZSet().add(second, "invalid", 1);
            assertThat(job.runOnce()).isTrue();
            assertThat(redisson.getLock(RedisKeys.RECONCILIATION_LOCK).isLocked()).isFalse();
            @SuppressWarnings("unchecked")
            ArgumentCaptor<Set<FailedOrder>> batches = ArgumentCaptor.forClass(Set.class);
            verify(reconciliation, times(2)).reconcileBatch(batches.capture());
            List<Set<FailedOrder>> values = batches.getAllValues();
            assertThat(values.get(0)).hasSize(500);
            assertThat(values.get(1)).hasSize(1);
            assertThat(values.stream().flatMap(Set::stream).map(FailedOrder::order)
                    .map(OrderCreateMessage::orderId).toList())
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
        var record = new FailedOrder(new OrderCreateMessage(42, 98003, 7), 100);
        assertThat(compensation.execute(record)).isNotEqualTo(OrderCompensationRedis.Result.RESTORED);
        assertThat(redis.hasKey(RedisKeys.activity(98003))).isFalse();
        assertThat(redis.hasKey(RedisKeys.failed(98003))).isFalse();
    }

    @Test
    void clearsOnlyTheScannedVersion() {
        String key = RedisKeys.failed(98004);
        var order = new OrderCreateMessage(42, 98004, 7);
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
}
