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
}
