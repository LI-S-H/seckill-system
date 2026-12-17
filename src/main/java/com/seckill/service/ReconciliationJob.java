package com.seckill.service;

import com.seckill.config.ReconciliationConfig;
import com.seckill.dto.FailedOrder;
import com.seckill.entity.SeckillActivity;
import com.seckill.entity.SeckillOrder;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "seckill.reconciliation", name = "enabled", havingValue = "true")
public class ReconciliationJob {
    public static final String LOCK_KEY = "seckill:lock:reconciliation";
    private static final Pattern FAILED_KEY = Pattern.compile("seckill:failed:\\{([1-9][0-9]*)}");
    private final RedissonClient locks;
    private final StringRedisTemplate redis;
    private final SeckillOrderMapper orders;
    private final ActivityMapper activities;
    private final FailedOrderHandler handler;
    private final ReconciliationConfig.Settings settings;

    /** 定时扫描所有异常集合。返回 false 表示其他实例持锁，true 表示完成扫描，单笔失败留待下轮。 */
    @Scheduled(initialDelayString = "${seckill.reconciliation.interval-ms}",
            fixedDelayString = "${seckill.reconciliation.interval-ms}")
    public boolean runOnce() {
        // 已结束的活动可能已从发布索引移除，因此直接扫描 failed 键。
        var keys = ScanOptions.scanOptions().match("seckill:failed:*").count(settings.scanCount()).build();
        var members = ScanOptions.scanOptions().count(settings.scanCount()).build();
        Set<FailedOrder> batch = new LinkedHashSet<>();

        var lock = locks.getLock(LOCK_KEY);
        if (!lock.tryLock()) {
            return false;
        }
        // 1. 扫描所有异常集合,获取所有活动 ID
        try (var cursor = redis.scan(keys)) {
            while (cursor.hasNext()) {
                String key = cursor.next();
                try {
                    // 2. 扫描单场活动，忽略格式错误的成员，同一批内去重
                    scanActivity(key, members, batch);
                } catch (RuntimeException e) {
                    log.error("扫描异常集合 {} 失败，保留记录", key, e);
                }
            }
            // 不足一批的记录跨活动累积，全部扫描结束后再处理尾批。
            reconcileBatch(batch);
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
        // 1. 获取当前活动所有异常订单
        try (var records = redis.opsForZSet().scan(key, options)) {
            while (records.hasNext()) {
                var record = records.next();
                try {
                    Double score = record.getScore();
                    if (score == null || !Double.isFinite(score) || score != score.longValue()) {
                        throw new IllegalArgumentException("异常记录分值无效");
                    }
                    // 2. 解析异常订单
                    var order = PendingRetryScript.parse(activityId, record.getValue());
                    batch.add(new FailedOrder(order, score.longValue()));
                } catch (IllegalArgumentException e) {
                    log.warn("活动 {} 异常成员 {} 无法解析，保留记录", activityId, record.getValue(), e);
                    continue;
                }
                // 3. 累积到 batch, 超过 batchSize 处理一次
                if (batch.size() >= settings.batchSize()) {
                    reconcileBatch(batch);
                    batch.clear();
                }
            }
        }
    }

    /** 每批查询一次订单，仅缺单时批量加载活动。单笔处理失败不影响其他订单。 */
    private void reconcileBatch(Set<FailedOrder> batch) {
        if (batch.isEmpty()) {
            return;
        }
        Set<Long> ids = new HashSet<>();
        Set<Long> conflicts = new HashSet<>();
        // 1. 记录重复订单 ID, 跳过重复订单
        for (FailedOrder failed : batch) {
            long id = failed.order().orderId();
            if (!ids.add(id)) {
                conflicts.add(id);
            }
        }
        // 2. 按主键索引查询结果，缺单时才需要商品、价格和结束时间。
        Map<Long, SeckillOrder> byId;
        try {
            byId = orders.findForReconciliation(ids).stream()
                    .collect(Collectors.toMap(SeckillOrder::getId, Function.identity()));
        } catch (RuntimeException e) {
            log.error("对账批量查询失败，本批共 {} 条", batch.size(), e);
            return;
        }
        Set<Long> missingActivities = batch.stream()
                .map(FailedOrder::order)
                .filter(order -> !conflicts.contains(order.orderId()) && !byId.containsKey(order.orderId()))
                .map(order -> order.activityId())
                .collect(Collectors.toSet());
        Map<Long, SeckillActivity> byActivity = Map.of();
        if (!missingActivities.isEmpty()) {
            try {
                byActivity = activities.selectByIds(missingActivities).stream()
                        .collect(Collectors.toMap(SeckillActivity::getId, Function.identity()));
            } catch (RuntimeException e) {
                // 活动查询失败不影响已落库订单；缺单留待下轮再补建。
                log.error("对账活动查询失败，保留未落库记录", e);
            }
        }
        // 3. 核对异常订单
        for (FailedOrder failed : batch) {
            long id = failed.order().orderId();
            if (conflicts.contains(id)) {
                log.error("同批存在不同的异常记录，跳过订单 {}", id);
                continue;
            }
            try {
                handler.reconcile(failed, byId.get(id), byActivity.get(failed.order().activityId()));
            } catch (RuntimeException e) {
                log.error("订单 {} 对账失败，保留异常记录", id, e);
            }
        }
    }
}
