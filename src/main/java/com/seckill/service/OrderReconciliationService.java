package com.seckill.service;

import com.seckill.dto.internal.FailedOrder;
import com.seckill.entity.SeckillActivity;
import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderStatus;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.redis.OrderCompensationRedis;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 异常订单对账业务。本类不开启事务：单条失败订单的 INSERT 必须先提交，再执行 Redis 补偿，
 * 避免 MySQL 回滚后 Redis 库存已被返还或异常记录已被清理。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OrderReconciliationService {
    private final SeckillOrderMapper orders;
    private final ActivityMapper activities;
    private final OrderCompensationRedis compensation;

    /**
     * 每批查询一次订单，仅缺单时批量加载活动。单笔处理失败不影响其他订单；调用方负责持有锁和扫描批次。
     *
     * @param batch 本轮扫描出的异常订单，方法不修改集合内容
     */
    public void reconcileBatch(Set<FailedOrder> batch) {
        if (batch.isEmpty()) {
            return;
        }
        Set<Long> ids = new HashSet<>();
        Set<Long> conflicts = new HashSet<>();
        // 1. 记录重复订单 ID，跳过重复订单。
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
                .map(OrderCreateMessage::activityId)
                .collect(Collectors.toSet());
        Map<Long, SeckillActivity> byActivity = Map.of();
        if (!missingActivities.isEmpty()) {
            try {
                byActivity = activities.selectByIds(missingActivities).stream()
                        .collect(Collectors.toMap(SeckillActivity::getId, Function.identity()));
            } catch (RuntimeException e) {
                // 活动查询失败不影响已落库订单，缺单留待下轮再补建。
                log.error("对账活动查询失败，保留未落库记录", e);
            }
        }
        // 3. 核对异常订单，单笔异常不阻断同批其他订单。
        for (FailedOrder failed : batch) {
            long id = failed.order().orderId();
            if (conflicts.contains(id)) {
                log.error("同批存在不同的异常记录，跳过订单 {}", id);
                continue;
            }
            try {
                reconcileOrder(failed, byId.get(id), byActivity.get(failed.order().activityId()));
            } catch (RuntimeException e) {
                log.error("订单 {} 对账失败，保留异常记录", id, e);
            }
        }
    }

    /**
     * 核对一笔异常。本方法和扫描任务均不打开事务，单条失败订单 INSERT 提交后才能执行 Redis 补偿。
     *
     * @param failed Redis 扫描出的原消息和分值
     * @param existing 批量查询得到的订单，仅含 id、userId、activityId、status，未落库时为 null
     * @param activity 批量预取的活动，仅补建失败订单需要，已落库或活动缺失时可为空
     */
    public void reconcileOrder(FailedOrder failed, SeckillOrder existing, SeckillActivity activity) {
        var message = failed.order();
        // 1. 未落库时补建 FAILED，只插单不扣 MySQL 库存。
        if (existing == null) {
            if (activity == null || activity.getId() != message.activityId() || activity.getEndTime() == null) {
                throw new IllegalStateException("活动 " + message.activityId() + " 缺少补建失败订单所需信息");
            }
            LocalDateTime now = LocalDateTime.now();
            SeckillOrder order = buildFailedOrder(message, activity, now);
            try {
                orders.insert(order);
                existing = order;
            } catch (DuplicateKeyException e) {
                // 并发下别人已插入同一订单号，复查一次后复用下面的身份与状态判断。
                existing = orders.selectById(message.orderId());
                if (existing == null) {
                    throw new IllegalStateException("订单 " + message.orderId() + " 插入冲突后复查为空", e);
                }
            }
        }
        // 2. 已有记录要核对 failed.order() 的三个 ID。身份冲突或未知状态保留并告警。
        if (existing.getUserId() != message.userId()
                || existing.getActivityId() != message.activityId()
                || existing.getId() != message.orderId()) {
            throw new IllegalArgumentException("异常订单身份或订单号与已存在记录不一致");
        }
        switch (OrderStatus.fromCode(existing.getStatus())) {
            // 取消订单的库存由取消流程处理，不能在投递对账时重复返还。
            case UNPAID, PAID, CANCELLED -> {
                if (!compensation.clearConfirmed(failed)) {
                    log.warn("订单 {} 异常记录已变更，未清理", message.orderId());
                }
            }
            case FAILED -> {
                var result = compensation.execute(failed);
                if (result == OrderCompensationRedis.Result.REVIEW) {
                    log.error("订单 {} 补偿需人工核对，保留异常记录", message.orderId());
                } else {
                    log.info("订单 {} 补偿结果 {}", message.orderId(), result);
                }
            }
        }
    }

    /** 按活动商品、秒杀价和结束时间补建创建失败的订单记录。 */
    private SeckillOrder buildFailedOrder(OrderCreateMessage message, SeckillActivity activity, LocalDateTime now) {
        SeckillOrder order = new SeckillOrder();
        order.setId(message.orderId());
        order.setUserId(message.userId());
        order.setActivityId(message.activityId());
        order.setProductId(activity.getProductId());
        order.setAmount(activity.getSeckillPrice());
        order.setStatus(OrderStatus.FAILED.getCode());
        // 失败订单不参与支付超时处理，必填的过期时间沿用活动结束时间。
        order.setExpireTime(activity.getEndTime());
        order.setCreateTime(now);
        order.setUpdateTime(now);
        return order;
    }
}
