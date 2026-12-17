package com.seckill.service;

import com.seckill.dto.FailedOrder;
import com.seckill.dto.SeckillOrderMessage;
import com.seckill.entity.SeckillActivity;
import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderStatus;
import com.seckill.mapper.SeckillOrderMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
@Slf4j
public class FailedOrderHandler {
    private final SeckillOrderMapper orders;
    private final CompensationScript compensation;

    /**
     * 核对一笔异常。本方法和扫描任务均不打开事务，单条失败订单 INSERT 提交后才能执行 Redis 补偿。
     * @param failed Redis 扫描出的原消息和分值
     * @param existing 批量查询得到的订单，仅含 id、userId、activityId、status，未落库时为 null
     * @param activity 批量预取的活动，仅补建失败订单需要，已落库或活动缺失时可为空
     */
    public void reconcile(FailedOrder failed, SeckillOrder existing, SeckillActivity activity) {
        var message = failed.order();
        // 1：未落库时补建 FAILED，只插单不扣 MySQL 库存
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
                // 并发下别人已插入同一订单号，复查一次后复用下面的身份与状态判断
                existing = orders.selectById(message.orderId());
                if (existing == null) {
                    throw new IllegalStateException("订单 " + message.orderId() + " 插入冲突后复查为空", e);
                }
            }
        }
        // 2：已有记录要核对 failed.order() 的三个 ID。身份冲突或未知状态保留并告警。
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
            case FAILED -> compensate(failed);
        }
    }

    /**
     * 执行补偿脚本，记录补偿结果
     */
    private void compensate(FailedOrder failed) {
        long orderId = failed.order().orderId();
        var result = compensation.execute(failed);
        if (result == CompensationScript.Result.REVIEW) {
            log.error("订单 {} 补偿需人工核对，保留异常记录", orderId);
        } else {
            log.info("订单 {} 补偿结果 {}", orderId, result);
        }
    }

    /**
     * 构建失败订单
     */
    private SeckillOrder buildFailedOrder(SeckillOrderMessage message, SeckillActivity activity, LocalDateTime now) {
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
