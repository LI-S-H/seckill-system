package com.seckill.service;

import com.seckill.config.SeckillProperties;
import com.seckill.dto.FailedOrder;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class CompensationScript {
    private static final DefaultRedisScript<Long> SCRIPT = script("lua/compensate.lua");
    private static final DefaultRedisScript<Long> CLEAR = script("lua/clear_failed.lua");
    private final StringRedisTemplate redis;

    private static DefaultRedisScript<Long> script(String path) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource(path));
        script.setResultType(Long.class);
        return script;
    }

    /** RESTORED 已返还，SKIPPED 已处理或记录更新，REVIEW 需人工核对。 */
    public enum Result {
        RESTORED, SKIPPED, REVIEW
    }

    /** 只在同一订单的 FAILED 已提交后调用。异常或无法确认时保留 failed 供复核。 */
    public Result execute(FailedOrder failed) {
        var order = failed.order();
        var keys = List.of(SeckillProperties.activityKey(order.activityId()),
                SeckillProperties.buyersKey(order.activityId()), SeckillProperties.failedKey(order.activityId()));
        Long result = redis.execute(SCRIPT, keys, Long.toString(order.userId()),
                Long.toString(order.orderId()), Long.toString(failed.failedAtMillis()));
        if (result == null) {
            throw new IllegalStateException("补偿脚本缺少返回值");
        }
        return switch (Math.toIntExact(result)) {
            case 1 -> Result.RESTORED;
            case 0 -> Result.SKIPPED;
            case -1 -> Result.REVIEW;
            default -> throw new IllegalStateException("未知补偿结果 " + result);
        };
    }

    /** 已确认正常落库的订单只清理原分值对应的异常记录，返回是否清理成功。 */
    public boolean clearConfirmed(FailedOrder failed) {
        Long result = redis.execute(CLEAR, List.of(SeckillProperties.failedKey(failed.order().activityId())),
                failed.member(), Long.toString(failed.failedAtMillis()));
        return Long.valueOf(1).equals(result);
    }
}
