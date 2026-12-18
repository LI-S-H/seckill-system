package com.seckill.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.seckill.dto.response.OrderDetail;
import com.seckill.entity.SeckillOrder;
import com.seckill.mapper.SeckillOrderMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
@RequiredArgsConstructor
public class SeckillOrderService {
    private final SeckillOrderMapper orders;

    /** 按订单号和当前用户编号查询。查无记录和无权访问均返回空，避免泄露他人订单。 */
    public Optional<OrderDetail> findOwned(long orderId, long userId) {
        var query = Wrappers.<SeckillOrder>lambdaQuery()
                .select(SeckillOrder::getId, SeckillOrder::getActivityId, SeckillOrder::getProductId,
                        SeckillOrder::getAmount, SeckillOrder::getStatus, SeckillOrder::getCreateTime,
                        SeckillOrder::getExpireTime, SeckillOrder::getPayTime, SeckillOrder::getCancelTime)
                .eq(SeckillOrder::getId, orderId)
                .eq(SeckillOrder::getUserId, userId);
        return Optional.ofNullable(orders.selectOne(query))
                .map(order -> new OrderDetail(order.getId().toString(), order.getActivityId(),
                        order.getProductId(), order.getAmount(), order.getStatus(), order.getCreateTime(),
                        order.getExpireTime(), order.getPayTime(), order.getCancelTime()));
    }
}
