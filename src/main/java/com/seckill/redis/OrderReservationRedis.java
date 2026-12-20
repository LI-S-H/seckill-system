package com.seckill.redis;

import com.seckill.config.SeckillProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/** 封装预扣脚本资源、键顺序和字符串序列化。业务结果由 SeckillService 判断。 */
@Component
@RequiredArgsConstructor
public class OrderReservationRedis {
    // 仅在 Redis 与应用的 UTC 日期不同时返回，脚本在此分支不会写入。
    private static final long UTC_DAY_MISMATCH = 7L;
    private static final DefaultRedisScript<List> SCRIPT = new DefaultRedisScript<>();

    static {
        SCRIPT.setLocation(new ClassPathResource("lua/seckill.lua"));
        SCRIPT.setResultType(List.class);
    }

    private final StringRedisTemplate redis;
    private final SeckillProperties properties;

    /**
     * 执行预扣脚本。
     *
     * @param activityId 活动编号，决定三把 Redis 键的哈希标签
     * @param userId 当前登录用户编号
     * @return 第一项为状态码，首次受理和重复购买时第二项为订单号字符串
     */
    public List<?> execute(long activityId, long userId) {
        LocalDate day = LocalDate.now(ZoneOffset.UTC);
        List<?> result = reserve(activityId, userId, day);
        if (result != null && result.size() == 2 && Long.valueOf(UTC_DAY_MISMATCH).equals(result.getFirst())) {
            // 跨 UTC 零点时仅重试一次，使用 Redis 返回的日期选择全局日序列。
            return reserve(activityId, userId, LocalDate.ofEpochDay((Long) result.get(1)));
        }
        return result;
    }

    /** 同一天内所有活动共用一个计数器。当前实现要求这四个键由同一 Redis 实例处理。 */
    private List<?> reserve(long activityId, long userId, LocalDate day) {
        List<String> keys = List.of(RedisKeys.activity(activityId), RedisKeys.buyers(activityId),
                RedisKeys.pending(activityId), RedisKeys.idGenerator("order", day));
        return redis.execute(SCRIPT, keys, Long.toString(userId), Long.toString(properties.retryDelay().toMillis()),
                Long.toString(day.toEpochDay()), Long.toString(RedisIdWorker.BEGIN_TIMESTAMP));
    }
}
