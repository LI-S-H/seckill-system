package com.seckill.job;

import com.seckill.config.ReconciliationConfig;
import com.seckill.dto.internal.FailedOrder;
import com.seckill.mq.message.SeckillOrderMessage;
import com.seckill.redis.RedisKeys;
import com.seckill.service.OrderReconciliationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "seckill.reconciliation", name = "enabled", havingValue = "true")
public class ReconciliationJob {
    private static final Pattern FAILED_KEY = Pattern.compile(RedisKeys.FAILED_KEY_REGEX);
    private final RedissonClient locks;
    private final StringRedisTemplate redis;
    private final OrderReconciliationService reconciliation;
    private final ReconciliationConfig.Settings settings;

    /** 定时扫描所有异常集合。返回 false 表示其他实例持锁，true 表示完成扫描，单笔失败留待下轮。 */
    @Scheduled(initialDelayString = "${seckill.reconciliation.interval-ms}",
            fixedDelayString = "${seckill.reconciliation.interval-ms}")
    public boolean runOnce() {
        // 已结束的活动可能已从发布索引移除，因此直接扫描 failed 键。
        var keys = ScanOptions.scanOptions().match(RedisKeys.FAILED_SCAN_PATTERN).count(settings.scanCount()).build();
        var members = ScanOptions.scanOptions().count(settings.scanCount()).build();
        Set<FailedOrder> batch = new LinkedHashSet<>();

        var lock = locks.getLock(RedisKeys.RECONCILIATION_LOCK);
        if (!lock.tryLock()) {
            return false;
        }
        try (var cursor = redis.scan(keys)) {
            // 1. 扫描所有异常集合，获取所有活动 ID。
            while (cursor.hasNext()) {
                String key = cursor.next();
                try {
                    // 2. 扫描单场活动，忽略格式错误的成员，同一批内去重。
                    scanActivity(key, members, batch);
                } catch (RuntimeException e) {
                    log.error("扫描异常集合 {} 失败，保留记录", key, e);
                }
            }
            // 3. 不足一批的记录跨活动累积，全部扫描结束后再处理尾批。
            reconciliation.reconcileBatch(batch);
            return true;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /** 扫描单场活动，忽略格式错误的成员，同一批内去重。 */
    private void scanActivity(String key, ScanOptions options, Set<FailedOrder> batch) {
        var match = FAILED_KEY.matcher(key);
        if (!match.matches()) {
            log.warn("跳过格式异常的对账键 {}", key);
            return;
        }
        long activityId = Long.parseLong(match.group(1));
        try (var records = redis.opsForZSet().scan(key, options)) {
            while (records.hasNext()) {
                var record = records.next();
                try {
                    Double score = record.getScore();
                    if (score == null || !Double.isFinite(score) || score != score.longValue()) {
                        throw new IllegalArgumentException("异常记录分值无效");
                    }
                    // 1. 解析异常订单，成员格式由消息类型统一校验。
                    var order = SeckillOrderMessage.parse(activityId, record.getValue());
                    batch.add(new FailedOrder(order, score.longValue()));
                } catch (IllegalArgumentException e) {
                    log.warn("活动 {} 异常成员 {} 无法解析，保留记录", activityId, record.getValue(), e);
                    continue;
                }
                // 2. 累积到一批后交给对账 Service 处理，传入快照避免调用方清理影响批内数据。
                if (batch.size() >= settings.batchSize()) {
                    reconciliation.reconcileBatch(new LinkedHashSet<>(batch));
                    batch.clear();
                }
            }
        }
    }
}
