package com.seckill.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.seckill.dto.response.OrderDetail;
import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderCancelReason;
import com.seckill.enums.OrderCancelResult;
import com.seckill.enums.OrderPayResult;
import com.seckill.enums.OrderStatus;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCancelMessage;
import com.seckill.mq.producer.OrderCancelProducer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class SeckillOrderService {
    private final SeckillOrderMapper orderMapper;
    // 默认环境不装配取消事务生产者，业务层需要显式判断取消功能是否可用。
    private final ObjectProvider<OrderCancelProducer> cancelProducers;

    /** 按订单号和当前用户编号查询。查无记录和无权访问均返回空，避免泄露他人订单。 */
    public Optional<OrderDetail> findOwned(long orderId, long userId) {
        var query = Wrappers.<SeckillOrder>lambdaQuery()
                .select(SeckillOrder::getId, SeckillOrder::getActivityId, SeckillOrder::getProductId,
                        SeckillOrder::getAmount, SeckillOrder::getStatus, SeckillOrder::getCreateTime,
                        SeckillOrder::getExpireTime, SeckillOrder::getPayTime, SeckillOrder::getCancelTime)
                .eq(SeckillOrder::getId, orderId)
                .eq(SeckillOrder::getUserId, userId);
        return Optional.ofNullable(orderMapper.selectOne(query))
                .map(order -> new OrderDetail(order.getId().toString(), order.getActivityId(),
                        order.getProductId(), order.getAmount(), order.getStatus(), order.getCreateTime(),
                        order.getExpireTime(), order.getPayTime(), order.getCancelTime()));
    }

    /** 模拟支付本人待支付订单，返回业务结果。 */
    public OrderPayResult pay(long orderId, long userId) {
        if (orderMapper.markPaid(orderId, userId) == 1) {
            return OrderPayResult.PAID;
        }
        SeckillOrder order = orderMapper.findOwnedOrder(orderId, userId);
        if (order == null) {
            return OrderPayResult.NOT_FOUND;
        }
        return switch (OrderStatus.fromCode(order.getStatus())) {
            case PAID -> OrderPayResult.ALREADY_PAID;
            case CANCELLED -> OrderPayResult.CANCELLED;
            case FAILED -> OrderPayResult.FAILED;
            case UNPAID -> {
                // 本人待支付订单未通过支付时间条件，复用超时入口按数据库时间再次裁决。
                OrderCancelResult result = cancel(orderId, null, OrderCancelReason.TIMEOUT);
                log.info("过期订单支付补救，orderId={}，cancelResult={}", orderId, result);
                yield result == OrderCancelResult.PAID ? OrderPayResult.ALREADY_PAID : OrderPayResult.EXPIRED;
            }
        };
    }

    /** 统一取消入口，支持用户主动取消和系统超时取消。 */
    public OrderCancelResult cancel(long orderId, Long userId, OrderCancelReason reason) {
        // 1. 读取本人订单（USER）或系统按订单号读取订单（TIMEOUT），取得可信的 orderId、activityId、userId；
        var orderDetail = orderMapper.findCancelState(orderId);
        if (orderDetail == null) {
            return OrderCancelResult.NOT_FOUND;
        }
        // 2. 预查只用于身份校验和构造 OrderCancelMessage，不能用预查结果裁决并发。
        if (reason == OrderCancelReason.USER && (userId == null || orderDetail.userId() != userId)) {
            return OrderCancelResult.NOT_FOUND;
        }
        // 3. 已支付、创建失败、已取消按当前状态直接返回，不发半消息。
        OrderStatus status = OrderStatus.fromCode(orderDetail.status());
        if (status == OrderStatus.PAID) {
            return OrderCancelResult.PAID;
        }
        if (status == OrderStatus.FAILED) {
            return OrderCancelResult.FAILED;
        }
        if (status == OrderStatus.CANCELLED) {
            return OrderCancelResult.ALREADY_CANCELLED;
        }
        if (reason == OrderCancelReason.TIMEOUT && !orderDetail.expired()) {
            return OrderCancelResult.NOT_DUE;
        }
        OrderCancelProducer producer = cancelProducers.getIfAvailable();
        if (producer == null) {
            return OrderCancelResult.UNAVAILABLE;
        }
        OrderCancelMessage message = new OrderCancelMessage(orderId, orderDetail.activityId(), orderDetail.userId(), reason);
        TransactionSendResult sent;
        try {
            sent = producer.send(message);
        } catch (RuntimeException e) {
            log.error("取消半消息发送失败，orderId={}，reason={}", orderId, reason, e);
            return classify(orderId, reason, OrderCancelResult.UNAVAILABLE);
        }
        // 半消息未可靠落盘时，释放消息可能丢失，只能返回 UNKNOWN。
        if (sent == null || sent.getSendStatus() != SendStatus.SEND_OK) {
            log.error("取消半消息未确认落盘，orderId={}", orderId);
            return OrderCancelResult.UNKNOWN;
        }
        // 提交结果不明时保留 UNKNOWN，交由 Broker 回查。
        return switch (sent.getLocalTransactionState()) {
            case COMMIT_MESSAGE -> OrderCancelResult.CANCELLED;
            case ROLLBACK_MESSAGE -> classify(orderId, reason, OrderCancelResult.UNKNOWN);
            case UNKNOW -> OrderCancelResult.UNKNOWN;
        };
    }

    /** 回查主库状态，根据原因分类取消结果。 */
    private OrderCancelResult classify(long orderId, OrderCancelReason reason, OrderCancelResult unpaid) {
        var latest = orderMapper.findCancelState(orderId);
        if (latest == null) {
            return OrderCancelResult.NOT_FOUND;
        }
        OrderStatus status = OrderStatus.fromCode(latest.status());
        return switch (status) {
            case CANCELLED -> OrderCancelResult.CANCELLED;
            case PAID -> OrderCancelResult.PAID;
            case FAILED -> OrderCancelResult.FAILED;
            default -> reason == OrderCancelReason.TIMEOUT && !latest.expired()
                    ? OrderCancelResult.NOT_DUE : unpaid;
        };
    }
}
