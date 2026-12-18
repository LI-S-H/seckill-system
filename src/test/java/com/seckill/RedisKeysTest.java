package com.seckill;

import com.seckill.redis.RedisKeys;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class RedisKeysTest {
    @Test
    void keepsExistingKeyStringsUnchanged() {
        assertThat(RedisKeys.loginCode("13900000001")).isEqualTo("seckill:code:13900000001");
        assertThat(RedisKeys.loginToken("abc")).isEqualTo("seckill:token:abc");
        assertThat(RedisKeys.ACTIVITIES).isEqualTo("seckill:activities");
        assertThat(RedisKeys.RECONCILIATION_LOCK).isEqualTo("seckill:lock:reconciliation");
        assertThat(RedisKeys.activity(1001)).isEqualTo("seckill:activity:{1001}");
        assertThat(RedisKeys.preparing(1001)).isEqualTo("seckill:preparing:{1001}");
        assertThat(RedisKeys.buyers(1001)).isEqualTo("seckill:buyers:{1001}");
        assertThat(RedisKeys.pending(1001)).isEqualTo("seckill:pending:{1001}");
        assertThat(RedisKeys.failed(1001)).isEqualTo("seckill:failed:{1001}");
        assertThat(RedisKeys.legacyStock(1001)).isEqualTo("seckill:stock:{1001}");
        assertThat(RedisKeys.idGenerator("order", LocalDate.of(2026, 12, 18)))
                .isEqualTo("seckill:icr:order:2026-12-18");
    }

    @Test
    void keepsFailedScanPatternAndRegexAligned() {
        assertThat(RedisKeys.FAILED_SCAN_PATTERN).isEqualTo("seckill:failed:*");
        assertThat(Pattern.compile(RedisKeys.FAILED_KEY_REGEX)
                .matcher(RedisKeys.failed(1001)).matches()).isTrue();
        assertThat(Pattern.compile(RedisKeys.FAILED_KEY_REGEX)
                .matcher("seckill:failed:{0}").matches()).isFalse();
    }
}
