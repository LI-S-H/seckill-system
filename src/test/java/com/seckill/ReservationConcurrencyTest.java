package com.seckill;

import com.seckill.redis.RedisKeys;
import com.seckill.redis.OrderReservationRedis;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;


/** 仅在一次性 Redis 中运行。 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
class ReservationConcurrencyTest {
    @Autowired OrderReservationRedis script;
    @Autowired StringRedisTemplate redis;

    @Test
    void distinctCustomersCannotOversell() throws Exception {
        race(1000, 100, false);
    }

    @Test
    void duplicateRequestsGetOriginalIdEvenAfterSellout() throws Exception {
        race(100, 1, true);
    }

    private void race(int requests, int stock, boolean sameUser) throws Exception {
        long id = ThreadLocalRandom.current().nextLong(1L << 40, 1L << 50);
        List<String> keys = List.of(RedisKeys.activity(id), RedisKeys.buyers(id), RedisKeys.pending(id));
        List<?> missing = script.execute(id, 1);

        assertThat(missing).isEqualTo(List.of(1L));
        long now = System.currentTimeMillis();
        redis.opsForHash().putAll(keys.get(0), Map.of("beginTime", Long.toString(now - 1000),
                "endTime", Long.toString(now + 60000), "stock", Integer.toString(stock)));
        redis.expire(keys.get(0), Duration.ofMinutes(2));
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<List<?>>> tasks = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < requests; i++) {
                int index = i;
                tasks.add(pool.submit(() -> {
                    gate.await();
                    return script.execute(id, sameUser ? 1 : index + 1);
                }));
            }
            gate.countDown();
            int accepted = 0;
            Map<String, String> buyers = new HashMap<>();
            List<String> duplicates = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                List<?> result = tasks.get(i).get(20, TimeUnit.SECONDS);
                if (Long.valueOf(0).equals(result.get(0))) {
                    String order = (String) result.get(1);
                    assertThat(Long.parseLong(order)).isPositive();
                    assertThat(result).isEqualTo(List.of(0L, order));
                    buyers.put(sameUser ? "1" : Integer.toString(i + 1), order);
                    accepted++;
                } else if (sameUser) {
                    assertThat(result.get(0)).isEqualTo(4L);
                    duplicates.add((String) result.get(1));
                } else {
                    assertThat(result).isEqualTo(List.of(5L));
                }
            }
            assertThat(accepted).isEqualTo(stock);
            assertThat(buyers.values()).doesNotHaveDuplicates();
            if (sameUser) {
                assertThat(duplicates).containsOnly(buyers.get("1"));
            }
            assertThat(redis.opsForHash().get(keys.get(0), "stock")).isEqualTo("0");
            assertThat(redis.<String, String>opsForHash().entries(keys.get(1))).isEqualTo(buyers);
            assertThat(redis.getExpire(keys.get(1))).isBetween(redis.getExpire(keys.get(0)) - 1,
                    redis.getExpire(keys.get(0)) + 1);
            var members = buyers.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue()).toList();
            assertThat(redis.opsForZSet().range(keys.get(2), 0, -1)).containsExactlyInAnyOrderElementsOf(members);
            assertThat(redis.getExpire(keys.get(2))).isEqualTo(-1L);
        }
    }
}
