package com.seckill.service;

import com.seckill.config.OrderProperties;
import com.seckill.dto.internal.OrderTerms;
import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderCancelReason;
import com.seckill.enums.OrderStatus;
import com.seckill.exception.StockInsufficientException;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCancelMessage;
import com.seckill.mq.message.SeckillOrderMessage;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class OrderTransactionService {
    private final ActivityMapper activityMapper;
    private final SeckillOrderMapper orderMapper;
    private final OrderProperties properties;

    /** 使用消息中的原订单号创建订单。插单与扣减库存必须同事务提交或回滚。 */
    @Transactional(rollbackFor = Exception.class)
    public void createOrder(SeckillOrderMessage message) {
        // 1. 获取活动详情，编号和单件秒杀价。
        OrderTerms terms = activityMapper.findOrderTerms(message.activityId());
        if (terms == null) {
            throw new IllegalArgumentException("活动不存在");
        }
        // 2. 构建待支付订单，创建时间和到期时间使用同一应用时间基准及配置化有效期。
        LocalDateTime now = terms.databaseTime();
        LocalDateTime expireTime = now.plus(properties.paymentTimeout());

        SeckillOrder order = new SeckillOrder();
        order.setId(message.orderId());
        order.setUserId(message.userId());
        order.setActivityId(message.activityId());
        order.setProductId(terms.productId());
        order.setAmount(terms.seckillPrice());
        order.setStatus(OrderStatus.UNPAID.getCode());
        order.setExpireTime(expireTime);
        order.setCreateTime(now);
        order.setUpdateTime(now);
        orderMapper.insert(order);

        // 3. 扣减库存
        int rowsAffected = activityMapper.deductStock(message.activityId());
        if (rowsAffected == 0) {
            throw new StockInsufficientException(message.activityId());
        }
    }

    /** 取消订单本地事务：条件取消订单并恢复 MySQL 库存，返回本次是否实际取消。 */
    @Transactional(rollbackFor = Exception.class)
    public boolean cancelOrder(OrderCancelMessage message) {
        // 1. 在一个 MySQL 事务中按 orderId、userId、activityId、status=1 条件取消，设置 status=4 和
        //    cancel_time=数据库当前时间；TIMEOUT 还要附加 expire_time <= 数据库当前时间条件。
        int cancelled = orderMapper.cancelUnpaid(message.orderId(), message.userId(), message.activityId(),
                message.reason() == OrderCancelReason.TIMEOUT);
        if (cancelled == 0) {
            return false;
        }
        // 2. 只有条件更新影响 1 行，才恢复该活动 MySQL 库存一件，要求 stock < initial_stock；
        //    恢复影响行数异常必须抛错回滚订单表和活动表。
        int restored = activityMapper.restoreStock(message.activityId());
        if (restored != 1) {
            // 异常处理：数据库异常或库存恢复异常向外抛出并让事务整体回滚；不要吞异常返回成功。
            throw new RestoreRejectedException("取消订单恢复库存失败，orderId=" + message.orderId()
                    + "，activityId=" + message.activityId() + "，restored=" + restored);
        }
        return true;
    }

    /** 库存条件更新明确失败，由事务代理回滚后交给监听器终止半消息。 */
    public static final class RestoreRejectedException extends RuntimeException {
        private RestoreRejectedException(String message) {
            super(message);
        }
    }
}
