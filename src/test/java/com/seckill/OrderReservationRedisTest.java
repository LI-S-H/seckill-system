package com.seckill;

import com.seckill.redis.OrderReservationRedis;
import com.seckill.redis.RedisIdWorker;
import com.seckill.redis.RedisKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class OrderReservationRedisTest {
    @Autowired OrderReservationRedis script;
    @Autowired StringRedisTemplate redis;

    @Test
    @EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
    void onlySuccessfulReservationsConsumeTheSharedSequence() {
        long a = ThreadLocalRandom.current().nextLong(1L << 40, 1L << 50);
        long start = System.currentTimeMillis();
        prepare(a, start);
        prepare(a + 1, start);
        List<?> first = script.execute(a, 1);
        assertThat(first.getFirst()).isEqualTo(0L);
        long id = Long.parseLong((String) first.get(1));
        assertThat(script.execute(a, 1)).isEqualTo(List.of(4L, Long.toString(id)));
        assertThat(script.execute(a, 2)).isEqualTo(List.of(5L));
        long next = Long.parseLong((String) script.execute(a + 1, 1).get(1));
        assertThat(next).isGreaterThan(id);
        assertThat(RedisIdWorker.latestCreatedMillis(id)).isBetween(start - 1000, System.currentTimeMillis() + 2000);
        if ((RedisIdWorker.latestCreatedMillis(id) - 1) / 86400000
                == (RedisIdWorker.latestCreatedMillis(next) - 1) / 86400000) {
            assertThat(next & 0xffffffffL).isEqualTo((id & 0xffffffffL) + 1);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
    void rejectsWrongDayAndSequenceOverflowBeforeStockWrites() {
        long a = ThreadLocalRandom.current().nextLong(1L << 40, 1L << 50);
        prepare(a, System.currentTimeMillis());
        var lua = new DefaultRedisScript<List>();
        lua.setLocation(new ClassPathResource("lua/seckill.lua"));
        lua.setResultType(List.class);
        // 独立序列用于边界测试，不能影响同一测试库中的当日计数器。
        var keys = List.of(RedisKeys.activity(a), RedisKeys.buyers(a), RedisKeys.pending(a), "test:seq:" + a);
        String epoch = "1767225600";
        var mismatch = redis.execute(lua, keys, "7", "5000", "-1", epoch);
        assertThat(mismatch.getFirst()).isEqualTo(7L);
        assertThat(redis.hasKey(keys.get(3))).isFalse();
        String day = mismatch.get(1).toString();
        for (String bad : List.of("broken", "-1", "4294967295")) {
            redis.opsForValue().set(keys.get(3), bad);
            assertThat(redis.execute(lua, keys, "7", "5000", day, epoch)).isEqualTo(List.of(6L));
            assertThat(redis.opsForHash().get(keys.get(0), "stock")).isEqualTo("1");
            assertThat(redis.hasKey(keys.get(1))).isFalse();
            assertThat(redis.hasKey(keys.get(2))).isFalse();
        }
        redis.opsForValue().set(keys.get(3), "4294967294");
        List<?> result = redis.execute(lua, keys, "7", "5000", day, epoch);
        long id = Long.parseLong((String) result.get(1));
        assertThat(id & 0xffffffffL).isEqualTo(0xffffffffL);
        assertThat(redis.opsForHash().get(keys.get(1), "7")).isEqualTo(Long.toString(id));
        assertThat(redis.opsForZSet().score(keys.get(2), "7:" + id)).isNotNull();
    }

    private void prepare(long id, long now) {
        String key = RedisKeys.activity(id);
        redis.opsForHash().putAll(key, Map.of("beginTime", Long.toString(now - 60000),
                "endTime", Long.toString(now + 60000), "stock", "1"));
        redis.expire(key, Duration.ofMinutes(2));
    }

    @Test
    void groupsKeysByActivityInLuaOrder() {
        assertThat(List.of(RedisKeys.activity(1001), RedisKeys.buyers(1001), RedisKeys.pending(1001)))
                .containsExactly("seckill:activity:{1001}", "seckill:buyers:{1001}", "seckill:pending:{1001}");
    }

    @Test
    void loadsScriptForMissingActivity() {

        List<?> result = script.execute(-1, 2001);
        assertThat(result).isEqualTo(List.of(1L));
    }
}
