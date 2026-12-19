package com.seckill;

import com.seckill.enums.OrderCancelReason;
import com.seckill.mq.message.OrderCancelMessage;
import com.seckill.redis.OrderReleaseRedis;
import com.seckill.redis.OrderReleaseRedis.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;

@ExtendWith(MockitoExtension.class)
class OrderReleaseRedisTest {
    private static final OrderCancelMessage MESSAGE =
            new OrderCancelMessage(900001, 1001, 2001, OrderCancelReason.USER);
    private static final List<String> KEYS =
            List.of("seckill:activity:{1001}", "seckill:buyers:{1001}");

    @Mock StringRedisTemplate redis;
    private OrderReleaseRedis releaseRedis() {
        return new OrderReleaseRedis(redis);
    }

    @ParameterizedTest
    @CsvSource({"1,RELEASED", "0,STALE_ORDER", "-1,MARKER_MISSING", "-2,ACTIVITY_MISSING", "-3,REVIEW"})
    void mapsScriptReturnCodeAndPassesKeysAndArgumentsInContractOrder(long code, Result expected) {
        doReturn(code).when(redis).execute(any(RedisScript.class), eq(KEYS), eq("2001"), eq("900001"));

        assertThat(releaseRedis().release(MESSAGE)).isEqualTo(expected);
    }

    @Test
    void rejectsMissingOrUnknownScriptResult() {
        doReturn(null).when(redis).execute(any(RedisScript.class), eq(KEYS), eq("2001"), eq("900001"));
        assertThatThrownBy(() -> releaseRedis().release(MESSAGE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未返回");

        doReturn(99L).when(redis).execute(any(RedisScript.class), eq(KEYS), eq("2001"), eq("900001"));
        assertThatThrownBy(() -> releaseRedis().release(MESSAGE))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未知");
    }
}
