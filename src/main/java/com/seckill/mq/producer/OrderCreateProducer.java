package com.seckill.mq.producer;

import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.redis.PendingOrderRedis;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile("cloud")
@RequiredArgsConstructor
public class OrderCreateProducer {
    private final RocketMQTemplate rocketMQTemplate;
    private final PendingOrderRedis pending;

    @Value("${seckill.mq.order-topic}")
    private String topic;

    /** 将预扣订单包装为 Spring 消息，业务键使用原始订单号，消息体交给模板转为 JSON。 */
    static Message<OrderCreateMessage> buildMessage(OrderCreateMessage order) {
        return MessageBuilder.withPayload(order)
                .setHeader(RocketMQHeaders.KEYS, Long.toString(order.orderId()))
                .build();
    }

    /**
     * 发起首次投递或补投。发送结果不确定时保留待投递记录，禁止直接回补库存。
     * @param order 预扣时生成的原始订单消息，补投不能生成新订单号
     */
    public void send(OrderCreateMessage order) {
        try {
            rocketMQTemplate.asyncSend(topic, buildMessage(order), new SendCallback() {
                @Override
                public void onSuccess(SendResult sendResult) {
                    SendStatus status = sendResult.getSendStatus();
                    if (status != SendStatus.SEND_OK) {
                        log.warn("订单 {} 投递未确认，状态为 {}，保留待投递记录", order.orderId(), status);
                        return;
                    }
                    try {
                        pending.remove(order);
                    } catch (Exception e) {
                        log.error("订单 {} 已投递但清除待投递记录失败，等待补投时依赖订单号去重",
                                order.orderId(), e);
                    }
                }

                @Override
                public void onException(Throwable throwable) {
                    log.error("订单 {} 异步投递失败，保留待投递记录", order.orderId(), throwable);
                }
            });
        } catch (Exception e) {
            log.error("订单 {} 提交发送任务失败，保留待投递记录", order.orderId(), e);
        }
    }
}
