package com.seckill.mq.consumer;

import com.seckill.mq.message.OrderTimeoutMessage;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderTimeoutProducer;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.service.OrderTransactionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.beans.factory.ObjectProvider;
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
public class OrderCreateConsumer implements RocketMQListener<OrderCreateMessage> {
    private final OrderTransactionService transactions;
    private final SeckillOrderMapper orders;
    // 超时提醒生产者默认关闭，必须用 ObjectProvider 可选获取，避免 cloud + consumer-enabled 但未开提醒时启动失败。
    private final ObjectProvider<OrderTimeoutProducer> timeoutProducers;

    /**
     * 消费一笔已获抢购资格的订单。正常返回表示确认消费，抛出异常交由 RocketMQ 重试。
     * @param message 入口生成的订单号、活动编号和用户编号，重投时必须保持不变
     */
    @Override
    public void onMessage(OrderCreateMessage message) {
        try {
            transactions.createOrder(message);
        } catch (DuplicateKeyException e) {
            boolean isDuplicate = orders.findIdentity(message.orderId())
                    .filter(message::equals)
                    .isPresent();
            if (!isDuplicate) {
                log.error("订单唯一键异常冲突，message={}", message, e);
                throw e;
            }
            return;
        } catch (Exception e) {
            log.error("创建订单 {} 失败", message.orderId(), e);
            throw e;
        }

        // 订单事务已提交，提醒失败交由到期扫描处理，不能触发下单重试。
        try {
            timeoutProducers.ifAvailable(producer -> producer.send(new OrderTimeoutMessage(message.orderId())));
        } catch (RuntimeException e) {
            log.debug("订单 {} 超时提醒未提交", message.orderId(), e);
        }
    }
}
