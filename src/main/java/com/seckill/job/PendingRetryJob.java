package com.seckill.job;

import com.seckill.config.SeckillProperties;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderCreateProducer;
import com.seckill.redis.PendingOrderRedis;
import com.seckill.redis.RedisIdWorker;
import com.seckill.redis.RedisKeys;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile("cloud")
@EnableScheduling
@ConditionalOnProperty(prefix = "seckill.reservation", name = "retry-enabled", havingValue = "true")
@RequiredArgsConstructor
public class PendingRetryJob {
    private final StringRedisTemplate redis;
    private final PendingOrderRedis pendingRedis;
    private final OrderCreateProducer producer;
    private final SeckillProperties properties;

    /** 上一轮结束后再计时。ZSCAN 只遍历活动索引，重复返回的活动由 Lua 领取条件保护。 */
    @Scheduled(fixedDelayString = "${seckill.reservation.scan-interval-ms}")
    public void run() {
        var options = ScanOptions.scanOptions().count(properties.scanCount()).build();
        try (var cursor = redis.opsForZSet().scan(RedisKeys.ACTIVITIES, options)) {
            while (cursor.hasNext()) {
                String id = cursor.next().getValue();
                try {
                    long activityId = Long.parseLong(id);
                    if (activityId <= 0 || !Long.toString(activityId).equals(id)) {
                        throw new IllegalArgumentException("活动编号无效");
                    }
                    retryActivity(activityId);
                } catch (RuntimeException e) {
                    log.error("活动 {} 补投处理失败，保留待投递记录", id, e);
                }
            }
        }
    }

    /**
     * 处理一场活动的待投递订单：领取、解析、判断补投窗口，超时转移或重新投递。
     * 单条异常不能阻断同批其他订单，领取的成员仍由 pending 持有。
     */
    private void retryActivity(long activityId) {
        var batch = pendingRedis.claim(activityId);
        for (String member : batch.members()) {
            try {
                // 1. 解析原始订单，成员格式由消息类型统一校验。
                var order = OrderCreateMessage.parse(activityId, member);
                // 2. 从订单号高 32 位还原生成时间，统一为毫秒后计算订单年龄。
                long ageMillis = batch.nowMillis() - RedisIdWorker.latestCreatedMillis(order.orderId());
                // 3. 超过补投窗口转入异常集合，禁止直接恢复库存。
                if (ageMillis >= properties.retryWindow().toMillis()) {
                    if (pendingRedis.moveToFailed(order, batch)) {
                        log.warn("订单 {} 超过补投窗口，已转入异常集合，活动 {}", order.orderId(), order.activityId());
                    }
                    continue;
                }
                // 4. 窗口内复用原订单号重新投递；发送前不删除 pending，由 SEND_OK 回调清理。
                producer.send(order);
            } catch (RuntimeException e) {
                log.error("补投订单处理失败，活动 {}，成员 {}", activityId, member, e);
            }
        }
    }
}
