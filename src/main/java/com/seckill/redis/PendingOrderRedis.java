package com.seckill.redis;

import com.seckill.config.SeckillProperties;
import com.seckill.mq.message.SeckillOrderMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/** 待投递订单的 Redis 操作：批量领取、确认删除和超时转移。 */
@Component
@RequiredArgsConstructor
public class PendingOrderRedis {
    private static final DefaultRedisScript<List> CLAIM = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> MOVE = new DefaultRedisScript<>();

    static {
        CLAIM.setLocation(new ClassPathResource("lua/claim.lua"));
        CLAIM.setResultType(List.class);
        MOVE.setLocation(new ClassPathResource("lua/move_failed.lua"));
        MOVE.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final SeckillProperties properties;

    /** Redis 领取时间、更新后的下次可领取时间（毫秒）和 userId:orderId 列表。 */
    public record Batch(long nowMillis, long retryAtMillis, List<String> members) {}

    /** 按活动编号领取一批到期记录。空批次不进入发送流程。 */
    public Batch claim(long activityId) {
        long delay = properties.retryDelay().toMillis();
        List<?> result = redis.execute(CLAIM,
                List.of(RedisKeys.ACTIVITIES, RedisKeys.pending(activityId)),
                Long.toString(activityId), Long.toString(delay), Integer.toString(properties.batchSize()));
        if (result == null) {
            throw new IllegalStateException("领取脚本未返回结果");
        }
        if (result.isEmpty()) {
            return new Batch(0, 0, List.of());
        }
        if (!(result.getFirst() instanceof Long now)) {
            throw new IllegalStateException("领取脚本返回值类型异常");
        }
        checkScriptResult("领取", now);
        if (now == 0) {
            throw new IllegalStateException("领取脚本未返回 Redis 毫秒时间");
        }
        return new Batch(now, Math.addExact(now, delay), result.stream().skip(1).map(String.class::cast).toList());
    }

    /** 仅在 Broker 确认 SEND_OK 后移除原订单的待投递记录，重复确认时成员可以已不存在。 */
    public void remove(SeckillOrderMessage order) {
        redis.opsForZSet().remove(RedisKeys.pending(order.activityId()), order.member());
    }

    /** 按原订单和本批领取分值做条件转移，返回是否由本次转入异常集合。 */
    public boolean moveToFailed(SeckillOrderMessage order, Batch batch) {
        long id = order.activityId();
        Long result = redis.execute(MOVE, List.of(RedisKeys.pending(id), RedisKeys.failed(id)),
                order.member(), Long.toString(batch.retryAtMillis()),
                Long.toString(batch.nowMillis()));
        if (result == null) {
            throw new IllegalStateException("异常转移脚本未返回结果");
        }
        checkScriptResult("异常转移", result);
        if (result > 1) {
            throw new IllegalStateException("异常转移脚本返回未知状态 " + result);
        }
        return result == 1;
    }

    /** 让定时任务在活动或订单级记录错误，正常的并发跳过无需告警。 */
    private static void checkScriptResult(String operation, long result) {
        if (result < 0) {
            String reason = switch (Math.toIntExact(result)) {
                case -1 -> "参数错误";
                case -2 -> "Redis 键类型异常";
                default -> "未知错误";
            };
            throw new IllegalStateException(operation + "脚本" + reason + "，状态码 " + result);
        }
    }
}
