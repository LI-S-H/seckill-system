package com.seckill.service;

import com.seckill.config.SeckillProperties;
import com.seckill.dto.SeckillOrderMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class PendingRetryScript {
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

    /** 按活动编号领取一批记录。空批次不进入发送流程。 */
    public Batch claim(long activityId) {
        long delay = properties.retryDelay().toMillis();
        List<?> result = redis.execute(CLAIM,
                List.of(SeckillProperties.ACTIVITIES, SeckillProperties.pendingKey(activityId)),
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

    /** 将活动编号和原始成员还原为消息，禁止改变成员格式，否则确认回调无法精确删除。 */
    public static SeckillOrderMessage parse(long activityId, String member) {
        int split = member.indexOf(':');
        if (split <= 0) {
            throw new IllegalArgumentException("待投递记录缺少用户或分隔符");
        }
        long userId = Long.parseLong(member.substring(0, split));
        long orderId = Long.parseLong(member.substring(split + 1));
        if (!member.equals(userId + ":" + orderId)) {
            throw new IllegalArgumentException("待投递记录格式不规范");
        }
        return new SeckillOrderMessage(orderId, activityId, userId);
    }

    /** 按原订单和本批领取分值做条件转移，返回是否由本次转入异常集合。 */
    public boolean moveToFailed(SeckillOrderMessage order, Batch batch) {
        long id = order.activityId();
        Long result = redis.execute(MOVE, List.of(SeckillProperties.pendingKey(id), SeckillProperties.failedKey(id)),
                order.userId() + ":" + order.orderId(), Long.toString(batch.retryAtMillis()),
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
