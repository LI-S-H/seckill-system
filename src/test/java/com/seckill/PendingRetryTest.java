package com.seckill;

import com.seckill.config.SeckillProperties;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderCreateProducer;
import com.seckill.job.PendingRetryJob;
import com.seckill.redis.PendingOrderRedis;
import com.seckill.redis.RedisKeys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import org.springframework.data.redis.core.ZSetOperations.TypedTuple;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
class PendingRetryTest {
    @Autowired StringRedisTemplate redis;
    @Autowired PendingOrderRedis scripts;
    @Autowired SeckillProperties properties;

    @Test
    void preservesLongIdsAndRejectsInvalidMembers() {
        var parsed = OrderCreateMessage.parse(42, "123:9223372036854775807");
        assertThat(parsed).isEqualTo(new OrderCreateMessage(Long.MAX_VALUE, 42, 123));
        assertThat(parsed.member()).isEqualTo("123:9223372036854775807");
        for (String member : List.of("1", "1:0", ":2", "1:2:3", "3:xyz", "01:2")) {
            assertThatThrownBy(() -> OrderCreateMessage.parse(42, member))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void scansIndexAndLeavesFutureMessagesUntouched() {
        long id = ThreadLocalRandom.current().nextLong(1L << 48, 1L << 50);
        String member = "123:9223372036854775807";
        long end = System.currentTimeMillis() + 600000;
        var zset = redis.opsForZSet();
        assertThat(zset.addIfAbsent(RedisKeys.ACTIVITIES, Long.toString(id), end)).isTrue();
        try {
            zset.add(RedisKeys.pending(id), member, end);
            OrderCreateProducer producer = mock(OrderCreateProducer.class);
            PendingOrderRedis spyScripts = spy(scripts);
            new PendingRetryJob(redis, spyScripts, producer, properties).run();
            verify(spyScripts, atLeastOnce()).claim(id);
            verifyNoInteractions(producer);
            assertThat(zset.score(RedisKeys.pending(id), member)).isEqualTo((double) end);
            assertThat(zset.score(RedisKeys.ACTIVITIES, Long.toString(id))).isEqualTo((double) end);
        } finally {
            zset.remove(RedisKeys.pending(id), member);
            zset.remove(RedisKeys.ACTIVITIES, Long.toString(id));
        }
    }

    @Test
    void claimsOnlyFirstFiveHundredDueMembersAndReschedulesTogether() {
        long id = ThreadLocalRandom.current().nextLong(1L << 48, 1L << 50);
        String key = RedisKeys.pending(id);
        var zset = redis.opsForZSet();
        Set<TypedTuple<String>> entries = new LinkedHashSet<>();
        for (int i = 1; i <= 501; i++) {
            entries.add(TypedTuple.of(i + ":9223372036854775807", (double) i));
        }
        assertThat(zset.addIfAbsent(RedisKeys.ACTIVITIES, Long.toString(id), 1)).isTrue();
        try {
            zset.add(key, entries);
            redis.expire(key, Duration.ofMinutes(1));
            var first = scripts.claim(id);
            assertThat(first.members()).hasSize(500).startsWith("1:9223372036854775807")
                    .endsWith("500:9223372036854775807");
            assertThat(zset.count(key, first.retryAtMillis(), first.retryAtMillis())).isEqualTo(500L);
            assertThat(zset.score(key, "501:9223372036854775807")).isEqualTo(501d);
            assertThat(scripts.claim(id).members()).containsExactly("501:9223372036854775807");
        } finally {
            redis.expire(key, Duration.ZERO);
            zset.remove(RedisKeys.ACTIVITIES, Long.toString(id));
        }
    }

    @Test
    void reportsBadArgumentsAndKeyTypesWithoutLosingMessages() {
        assertThatThrownBy(() -> scripts.claim(0)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("参数");
        long id = ThreadLocalRandom.current().nextLong(1L << 48, 1L << 50);
        String key = RedisKeys.pending(id);
        String failed = RedisKeys.failed(id);
        var order = new OrderCreateMessage(99, id, 8);
        var batch = new PendingOrderRedis.Batch(100, 5100, List.of("8:99"));
        redis.opsForValue().set(key, "invalid", Duration.ofSeconds(30));
        try {
            assertThatThrownBy(() -> scripts.claim(id)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("类型");
            redis.expire(key, Duration.ZERO);
            redis.opsForZSet().add(key, "8:99", 5100);
            redis.opsForValue().set(failed, "invalid", Duration.ofSeconds(30));
            assertThatThrownBy(() -> scripts.moveToFailed(order, batch)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("类型");
            assertThat(redis.opsForZSet().score(key, "8:99")).isEqualTo(5100d);
        } finally {
            redis.expire(key, Duration.ZERO);
            redis.expire(failed, Duration.ZERO);
        }
    }

    @Test
    void ignoresStaleClaimsAndRepeatedTransfers() {
        long id = ThreadLocalRandom.current().nextLong(1L << 48, 1L << 50);
        String key = RedisKeys.pending(id);
        String failed = RedisKeys.failed(id);
        var order = new OrderCreateMessage(99, id, 8);
        var batch = new PendingOrderRedis.Batch(100, 5100, List.of("8:99"));
        try {
            assertThat(scripts.moveToFailed(order, batch)).isFalse();
            redis.opsForZSet().add(key, "8:99", 10100);
            assertThat(scripts.moveToFailed(order, batch)).isFalse();
            assertThat(redis.hasKey(failed)).isFalse();
            redis.opsForZSet().add(key, "8:99", 5100);
            assertThat(scripts.moveToFailed(order, batch)).isTrue();
            assertThat(redis.opsForZSet().score(failed, "8:99")).isEqualTo(100d);
            assertThat(redis.hasKey(key)).isFalse();
            assertThat(scripts.moveToFailed(order, batch)).isFalse();
        } finally {
            redis.expire(key, Duration.ZERO);
            redis.expire(failed, Duration.ZERO);
        }
    }
}
