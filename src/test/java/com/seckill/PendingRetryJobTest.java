package com.seckill;

import com.seckill.config.SeckillProperties;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderCreateProducer;
import com.seckill.job.PendingRetryJob;
import com.seckill.redis.PendingOrderRedis;
import com.seckill.redis.PendingOrderRedis.Batch;
import com.seckill.redis.RedisIdWorker;
import com.seckill.redis.RedisKeys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;

import java.time.Duration;
import java.util.List;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PendingRetryJobTest {
    private static final long ORDER_ID = (10_000L << 32) | 123L;
    private static final long CREATED = RedisIdWorker.latestCreatedMillis(ORDER_ID);
    private static final OrderCreateMessage ORDER = new OrderCreateMessage(ORDER_ID, 42, 7);
    private static final String MEMBER = "7:" + ORDER_ID;

    @Mock StringRedisTemplate redis;
    @Mock ZSetOperations<String, String> activities;
    @Mock Cursor<TypedTuple<String>> cursor;
    @Mock PendingOrderRedis scripts;
    @Mock OrderCreateProducer producer;
    private PendingRetryJob job;

    @BeforeEach
    void setUp() {
        var properties = new SeckillProperties(Duration.ofHours(24), Duration.ofSeconds(5),
                Duration.ofSeconds(30), 100, 500);
        job = new PendingRetryJob(redis, scripts, producer, properties);
        when(redis.opsForZSet()).thenReturn(activities);
        when(activities.scan(eq(RedisKeys.ACTIVITIES), any(ScanOptions.class))).thenReturn(cursor);
        when(cursor.hasNext()).thenReturn(true, false);
        when(cursor.next()).thenReturn(TypedTuple.of("42", 1d));
    }

    @Test
    void resendsOriginalMessageJustBeforeDeadlineEvenAfterActivityEnds() {
        var batch = new Batch(CREATED + 29_999, CREATED + 34_999, List.of(MEMBER));
        when(scripts.claim(42)).thenReturn(batch);

        job.run();

        verify(producer).send(ORDER);
        verify(scripts, never()).moveToFailed(any(), any());
        verify(cursor).close();
    }

    @Test
    void transfersAtDeadlineWithoutResendingAfterConcurrentAcknowledgment() {
        var batch = new Batch(CREATED + 30_000, CREATED + 35_000, List.of(MEMBER));
        when(scripts.claim(42)).thenReturn(batch);
        when(scripts.moveToFailed(ORDER, batch)).thenReturn(false);

        job.run();

        verify(scripts).moveToFailed(ORDER, batch);
        verifyNoInteractions(producer);
    }

    @Test
    void processesOtherMembersWhenOneTransferFails() {
        long recentId = ORDER_ID + (25L << 32);
        var batch = new Batch(CREATED + 31_000, CREATED + 36_000,
                List.of(MEMBER, "8:" + recentId));
        when(scripts.claim(42)).thenReturn(batch);
        when(scripts.moveToFailed(ORDER, batch)).thenThrow(new IllegalStateException("模拟异常集合类型错误"));

        job.run();

        verify(scripts).moveToFailed(ORDER, batch);
        verify(producer).send(new OrderCreateMessage(recentId, 42, 8));
        verifyNoMoreInteractions(producer);
    }
}
