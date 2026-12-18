package com.seckill.service;

import com.seckill.dto.internal.OrderTerms;
import com.seckill.mq.message.SeckillOrderMessage;
import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderStatus;
import com.seckill.exception.StockInsufficientException;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class OrderTransactionService {
    private final ActivityMapper activities;
    private final SeckillOrderMapper orders;

    /** 使用消息中的原订单号创建订单。插单与扣减库存必须同事务提交或回滚。 */
    @Transactional(rollbackFor = Exception.class)
    public void createOrder(SeckillOrderMessage message) {
        // 1. 获取活动详情，编号和单件秒杀价
        OrderTerms terms = activities.findOrderTerms(message.activityId());
        if (terms == null) {
            throw new IllegalArgumentException("活动不存在");
        }
        // 2. 构建待支付订单
        LocalDateTime expireTime = LocalDateTime.now().plusMinutes(15);

        SeckillOrder order = new SeckillOrder();
        order.setId(message.orderId());
        order.setUserId(message.userId());
        order.setActivityId(message.activityId());
        order.setProductId(terms.productId());
        order.setAmount(terms.seckillPrice());
        order.setStatus(OrderStatus.UNPAID.getCode());
        order.setExpireTime(expireTime);
        order.setCreateTime(LocalDateTime.now());
        order.setUpdateTime(LocalDateTime.now());
        orders.insert(order);

        // 3. 扣减库存
        int rowsAffected = activities.deductStock(message.activityId());
        if (rowsAffected == 0) {
            throw new StockInsufficientException(message.activityId());
        }
    }
}
