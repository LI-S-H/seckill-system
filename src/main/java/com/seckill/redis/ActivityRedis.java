package com.seckill.redis;

import com.seckill.exception.ActivityStockException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/** 活动缓存发布和库存读取的 Redis 操作。 */
@Component
@RequiredArgsConstructor
public class ActivityRedis {
    private static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>();

    static {
        PUBLISH.setLocation(new ClassPathResource("lua/publish.lua"));
        PUBLISH.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;

    /**
     * 按发布脚本约定的键顺序执行预热或开放。
     *
     * @param activityId 活动编号
     * @param phase prepare 只写临时键，activate 开放正式键并登记活动索引
     * @param beginMillis 开始时间毫秒
     * @param endMillis 结束时间毫秒
     * @param stock 活动剩余库存
     * @param expiresAtMillis 活动缓存绝对过期时间毫秒
     * @param initialStock 活动初始库存上限
     * @return 脚本是否确认缓存就绪
     */
    public boolean publish(long activityId, String phase, long beginMillis, long endMillis,
                           int stock, long expiresAtMillis, int initialStock) {
        List<String> keys = List.of(RedisKeys.activity(activityId),
                RedisKeys.preparing(activityId), RedisKeys.ACTIVITIES);
        Long ready = redis.execute(PUBLISH, keys, phase, Long.toString(beginMillis), Long.toString(endMillis),
                Integer.toString(stock), Long.toString(expiresAtMillis), Integer.toString(initialStock),
                Long.toString(activityId));
        return Long.valueOf(1).equals(ready);
    }

    /**
     * 读取活动实时库存。正式键缺失时兼容读取旧版展示键。
     *
     * @param activityId 活动编号
     * @return 剩余库存，键不存在时返回 null
     * @throws ActivityStockException 库存字段不是非负整数
     */
    public Integer findStock(long activityId) {
        String stock = redis.<String, String>opsForHash().get(RedisKeys.activity(activityId), "stock");
        if (stock == null) {
            stock = redis.opsForValue().get(RedisKeys.legacyStock(activityId));
        }
        if (stock == null) {
            return null;
        }
        try {
            int remaining = Integer.parseInt(stock);
            if (remaining >= 0) {
                return remaining;
            }
        } catch (NumberFormatException ignored) {
            // 库存损坏属于服务异常，不能被全局参数校验误报成手机号错误。
        }
        throw new ActivityStockException();
    }
}
