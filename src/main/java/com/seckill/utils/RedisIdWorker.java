package com.seckill.utils;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.time.ZoneOffset;

@Component
@RequiredArgsConstructor
public class RedisIdWorker {
    private static final long BEGIN_TIMESTAMP = 1767225600L;
    private final StringRedisTemplate redis;

    /** 按业务前缀隔离序列，返回高位为 UTC 相对秒数、低位为当日序号的 ID。 */
    public long nextId(String keyPrefix) {
        Instant now = Instant.now();
        String key = "seckill:icr:" + keyPrefix + ":" + now.atOffset(ZoneOffset.UTC).toLocalDate();
        Long count = redis.opsForValue().increment(key);
        if (count == null || count <= 0 || count > 0xffffffffL) {
            throw new IllegalStateException("当日序号不可用");
        }
        return ((now.getEpochSecond() - BEGIN_TIMESTAMP) << 32) | count;
    }

    /** 订单号高 32 位是生成时的秒数；返回该秒内最晚可能的创建毫秒，用于保守估算订单年龄。 */
    public static long latestCreatedMillis(long id) {
        return (((id >>> 32) + BEGIN_TIMESTAMP + 1) * 1000);
    }
}
