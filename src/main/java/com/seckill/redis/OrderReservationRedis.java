package com.seckill.redis;

import com.seckill.config.SeckillProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/** 封装预扣脚本资源、键顺序和字符串序列化。业务结果由 SeckillService 判断。 */
@Component
@RequiredArgsConstructor
public class OrderReservationRedis {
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
     * @param orderId 本次生成的候选订单号
     * @return 第一项为 Long 状态码，首次受理和重复购买时第二项为 String 订单号
     */
    public List<?> execute(long activityId, long userId, long orderId) {
        List<String> keys = List.of(RedisKeys.activity(activityId),
                RedisKeys.buyers(activityId), RedisKeys.pending(activityId));
        return redis.execute(SCRIPT, keys,
                Long.toString(userId),
                Long.toString(orderId),
                Long.toString(properties.retryDelay().toMillis()));
    }
}
