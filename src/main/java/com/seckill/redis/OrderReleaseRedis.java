package com.seckill.redis;

import com.seckill.mq.message.OrderCancelMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/** 取消订单后的 Redis 库存释放脚本封装。具体幂等释放逻辑由作者在 cancel_order.lua 中完成。 */
@Component
@RequiredArgsConstructor
public class OrderReleaseRedis {
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>();

    static {
        SCRIPT.setLocation(new ClassPathResource("lua/cancel_order.lua"));
        SCRIPT.setResultType(Long.class);
    }

    /**
     * 1 = 原购买标记匹配并完成释放（删除标记并库存 +1）；
     * 0 = 标记属于新订单，保留新标记且禁止加库存；
     * -1 = 购买标记缺失，按重复释放确认，不加库存；
     * -2 = 活动缓存缺失，需确认是否已过自然过期；
     * -3 = 参数、键类型或库存字段异常，需核对。
     */
    public enum Result {
        RELEASED(1),
        STALE_ORDER(0),
        MARKER_MISSING(-1),
        ACTIVITY_MISSING(-2),
        REVIEW(-3);

        private final int code;

        Result(int code) {
            this.code = code;
        }

        private static Result fromCode(int code) {
            for (Result result : values()) {
                if (result.code == code) {
                    return result;
                }
            }
            throw new IllegalStateException("未知库存释放结果 " + code);
        }
    }

    private final StringRedisTemplate redis;

    /**
     * 执行库存释放脚本，KEYS 依次为活动 Hash 和购买记录 Hash，ARGV 依次为用户编号和原订单号字符串。
     * Redis 连接或执行异常直接向外传播，由消费者触发有界重试。
     *
     * @param message 已取消订单的释放消息
     * @return 脚本结果对应的业务分类，未知返回码抛出异常
     */
    public Result release(OrderCancelMessage message) {
        List<String> keys = List.of(RedisKeys.activity(message.activityId()),
                RedisKeys.buyers(message.activityId()));
        Long result = redis.execute(SCRIPT, keys,
                Long.toString(message.userId()), Long.toString(message.orderId()));
        if (result == null) {
            throw new IllegalStateException("库存释放脚本未返回结果");
        }
        return Result.fromCode(Math.toIntExact(result));
    }
}
