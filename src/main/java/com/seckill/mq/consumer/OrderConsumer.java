package com.seckill.mq.consumer;

import com.seckill.mq.message.SeckillOrderMessage;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.service.OrderTransactionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile("cloud")
@ConditionalOnProperty(prefix = "seckill.mq", name = "consumer-enabled", havingValue = "true")
@RocketMQMessageListener(
        topic = "${seckill.mq.order-topic}",
        consumerGroup = "${seckill.mq.consumer-group}",
        maxReconsumeTimes = 3)
@RequiredArgsConstructor
public class OrderConsumer implements RocketMQListener<SeckillOrderMessage> {
    private final OrderTransactionService transactions;
    private final SeckillOrderMapper orders;

    /**
     * 消费一笔已获抢购资格的订单。正常返回表示确认消费，抛出异常交由 RocketMQ 重试。
     * @param message 入口生成的订单号、活动编号和用户编号，重投时必须保持不变
     */
    @Override
    public void onMessage(SeckillOrderMessage message) {
        // 1. 在 try 中直接调用 transactions.createOrder(message)，成功后正常返回。
        try {
            transactions.createOrder(message);
        } catch (DuplicateKeyException e) {
            // 2. 只在捕获 Spring 的 DuplicateKeyException 后调用 orders.findIdentity(message.orderId())。
            boolean isDuplicate = orders.findIdentity(message.orderId())
                    .filter(message::equals)
                    .isPresent();
            if (!isDuplicate) {
                log.error("订单唯一键异常冲突，message={}", message, e);
                throw e;
            }
        } catch (Exception e) {
            log.error("创建订单 {} 失败", message.orderId(), e);
            throw e;
        }
    }
}
