package com.seckill.service;

import com.seckill.config.SeckillProperties;
import com.seckill.dto.SeckillOrderMessage;
import com.seckill.mq.producer.OrderProducer;
import com.seckill.utils.RedisIdWorker;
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
    private final PendingRetryScript scripts;
    private final OrderProducer producer;
    private final SeckillProperties properties;

    /** 上一轮结束后再计时。ZSCAN 只遍历活动索引，重复返回的活动由 Lua 领取条件保护。 */
    @Scheduled(fixedDelayString = "${seckill.reservation.scan-interval-ms}")
    public void run() {
        var options = ScanOptions.scanOptions().count(properties.scanCount()).build();
        try (var cursor = redis.opsForZSet().scan(SeckillProperties.ACTIVITIES, options)) {
            while (cursor.hasNext()) {
                String id = cursor.next().getValue();
                try {
                    long activityId = Long.parseLong(id);
                    if (activityId <= 0 || !Long.toString(activityId).equals(id)) {
                        throw new IllegalArgumentException("活动编号无效");
                    }
                    process(activityId);
                } catch (RuntimeException e) {
                    log.error("活动 {} 补投处理失败，保留待投递记录", id, e);
                }
            }
        }
    }

    /** 单条异常不能阻断同一批其他订单，领取的成员仍由 pending 持有。 */
    private void process(long activityId) {
        var batch = scripts.claim(activityId);
        for (String member : batch.members()) {
            try {
                retry(PendingRetryScript.parse(activityId, member), batch);
            } catch (RuntimeException e) {
                log.error("补投订单处理失败，活动 {}，成员 {}", activityId, member, e);
            }
        }
    }

    /** 只处理本轮领取的原始订单，不能再次预扣。 */
    private void retry(SeckillOrderMessage order, PendingRetryScript.Batch batch) {
        // 按 RedisIdWorker 的起始秒数和订单号高 32 位还原生成时间，统一为毫秒。
        long ageMillis = batch.nowMillis() - RedisIdWorker.latestCreatedMillis(order.orderId());
        // 用 batch.nowMillis() 比较订单年龄与 properties.retryWindow().toMillis()，注意秒级精度。
        if (ageMillis >= properties.retryWindow().toMillis()) {
            if (scripts.moveToFailed(order, batch)) {
                // 达到窗口时调用 scripts.moveToFailed(order, batch) 后返回，禁止直接恢复库存。
                log.warn("订单 {} 超过补投窗口，已转入异常集合，活动 {}", order.orderId(), order.activityId());
            }
            return;
        }
        // 窗口内调用 producer.send(order)，复用原订单号和 SEND_OK 回调，发送前不要移除 pending
        producer.send(order);
    }
}
