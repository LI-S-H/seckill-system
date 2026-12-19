package com.seckill.mq.transaction;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderStatus;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCancelMessage;
import com.seckill.service.OrderTransactionService;
import com.seckill.service.OrderTransactionService.RestoreRejectedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionListener;
import org.apache.rocketmq.spring.core.RocketMQLocalTransactionState;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.messaging.Message;
import org.springframework.stereotype.Component;

/**
 * 取消订单事务监听器，绑定 orderCancelRocketMQTemplate 对应的生产组。
 * 入参消息体可通过 OrderCancelMessage.parse(message, json) 解析；不能依赖线程上下文或只存在本机的 arg。
 */
@Slf4j
@Component
@Profile("cloud")
@ConditionalOnProperty(prefix = "seckill.mq", name = "cancel-enabled", havingValue = "true")
@RocketMQTransactionListener(rocketMQTemplateBeanName = "orderCancelRocketMQTemplate")
@RequiredArgsConstructor
public class OrderCancelTransactionListener implements RocketMQLocalTransactionListener {
    private final OrderTransactionService transactions;
    private final SeckillOrderMapper orders;
    private final ObjectMapper json;

    /** 执行本地取消事务并返回提交、回滚或未知状态。 */
    @Override
    public RocketMQLocalTransactionState executeLocalTransaction(Message message, Object arg) {
        OrderCancelMessage cancel;
        try {
            cancel = OrderCancelMessage.parse(message, json);
        } catch (RuntimeException e) {
            // 消息体损坏时无法执行任何本地事务，直接回滚，避免 Broker 无意义回查。
            log.error("取消消息无法解析，回滚半消息", e);
            return RocketMQLocalTransactionState.ROLLBACK;
        }
        try {
            // 必须经由独立 Bean 的事务代理执行，监听器自身不开事务，也不在事务中访问 Redis。
            boolean cancelled = transactions.cancelOrder(cancel);
            if (cancelled) {
                log.info("本地取消事务已提交，orderId={}，activityId={}，userId={}，reason={}",
                        cancel.orderId(), cancel.activityId(), cancel.userId(), cancel.reason());
                return RocketMQLocalTransactionState.COMMIT;
            }
            log.info("本地取消条件更新 0 行，回滚半消息，orderId={}，reason={}", cancel.orderId(), cancel.reason());
            return RocketMQLocalTransactionState.ROLLBACK;
        } catch (RestoreRejectedException e) {
            log.error("库存恢复被拒绝，取消事务已回滚，orderId={}", cancel.orderId(), e);
            return RocketMQLocalTransactionState.ROLLBACK;
        } catch (RuntimeException e) {
            // 异常可能发生在提交阶段，无法确定是否已提交，交给 Broker 回查裁决。
            log.error("本地取消事务异常，返回 UNKNOWN 待回查，orderId={}，activityId={}，userId={}，reason={}",
                    cancel.orderId(), cancel.activityId(), cancel.userId(), cancel.reason(), e);
            return RocketMQLocalTransactionState.UNKNOWN;
        }
    }

    /** 处理 Broker 对 UNKNOWN 半消息的事务回查。 */
    @Override
    public RocketMQLocalTransactionState checkLocalTransaction(Message message) {
        // 只查询已提交的订单状态，回查不能重做取消。
        OrderCancelMessage cancel;
        try {
            cancel = OrderCancelMessage.parse(message, json);
        } catch (RuntimeException e) {
            log.error("回查消息无法解析，返回 UNKNOWN 供人工核对", e);
            return RocketMQLocalTransactionState.UNKNOWN;
        }
        // 2. 事务代理正常返回后才确认本地提交：本次取消已提交 -> COMMIT。
        SeckillOrder order;
        try {
            order = orders.selectById(cancel.orderId());
        } catch (RuntimeException e) {
            log.error("回查订单 {} 数据库异常，返回 UNKNOWN", cancel.orderId(), e);
            return RocketMQLocalTransactionState.UNKNOWN;
        }
        // 3. 明确本次取消回滚且无须释放 -> ROLLBACK。
        if (order == null) {
            log.error("回查订单 {} 不存在，返回 UNKNOWN 供人工核对，activityId={}，userId={}，reason={}",
                    cancel.orderId(), cancel.activityId(), cancel.userId(), cancel.reason());
            return RocketMQLocalTransactionState.UNKNOWN;
        }
        if (order.getUserId() != cancel.userId() || order.getActivityId() != cancel.activityId()) {
            log.error("回查订单 {} 身份冲突，回滚半消息，期望 userId={}，activityId={}，实际 userId={}，activityId={}",
                    cancel.orderId(), cancel.userId(), cancel.activityId(), order.getUserId(), order.getActivityId());
            return RocketMQLocalTransactionState.ROLLBACK;
        }
        // 4. 结果判断与回查规则遵循 必要时按原订单号查询主库。
        OrderStatus status;
        try {
            status = OrderStatus.fromCode(order.getStatus());
        } catch (IllegalArgumentException e) {
            log.error("回查订单 {} 状态未知，返回 UNKNOWN 供人工核对，status={}",
                    cancel.orderId(), order.getStatus(), e);
            return RocketMQLocalTransactionState.UNKNOWN;
        }
        return switch (status) {
            case CANCELLED -> {
                log.info("回查确认订单 {} 已取消，提交半消息", cancel.orderId());
                yield RocketMQLocalTransactionState.COMMIT;
            }
            case PAID, FAILED -> {
                log.warn("回查订单 {} 状态为 {}，回滚半消息", cancel.orderId(), status);
                yield RocketMQLocalTransactionState.ROLLBACK;
            }
            case UNPAID -> {
                log.warn("回查订单 {} 仍为待支付，返回 UNKNOWN，reason={}", cancel.orderId(), cancel.reason());
                yield RocketMQLocalTransactionState.UNKNOWN;
            }
        };
    }
}
