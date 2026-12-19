package com.seckill.mq.consumer;

import com.seckill.config.SeckillProperties;
import com.seckill.entity.SeckillActivity;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mq.message.OrderCancelMessage;
import com.seckill.redis.OrderReleaseRedis;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** 消费取消事务提交后的消息，异步释放 Redis 购买资格和活动库存。 */
@Slf4j
@Component
@Profile("cloud")
@ConditionalOnProperty(prefix = "seckill.mq", name = "release-consumer-enabled", havingValue = "true")
@RocketMQMessageListener(
        topic = "${seckill.mq.cancel-topic}",
        consumerGroup = "${seckill.mq.release-consumer-group}",
        maxReconsumeTimes = 3)
@RequiredArgsConstructor
public class OrderReleaseConsumer implements RocketMQListener<OrderCancelMessage> {
    private final OrderReleaseRedis releaseRedis;
    private final ActivityMapper activities;
    private final SeckillProperties seckillProperties;

    /** 消费已提交的取消消息，按脚本结果决定 ACK、跳过或抛异常重试。 */
    @Override
    public void onMessage(OrderCancelMessage message) {
        OrderReleaseRedis.Result result = releaseRedis.release(message);
        // 2. 按脚本结果分流：只有无法确认或损坏的情况才抛异常进入重试/死信。
        switch (result) {
            case RELEASED -> log.info("订单 {} 已释放 Redis 库存，userId={}，activityId={}，reason={}",
                    message.orderId(), message.userId(), message.activityId(), message.reason());
            case STALE_ORDER -> log.warn("订单 {} 释放消息命中新订单标记，保留标记且不加库存，userId={}，activityId={}，reason={}",
                    message.orderId(), message.userId(), message.activityId(), message.reason());
            case ACTIVITY_MISSING -> handleActivityMissing(message);
            // 正常重投时原标记已经删除。缺失时只确认消息，不凭缺失推断库存需要再加一。
            case MARKER_MISSING -> log.warn("购买标记缺失，按重复释放确认，不再加库存，orderId={}，userId={}，activityId={}",
                    message.orderId(), message.userId(), message.activityId());
            case REVIEW -> {
                log.error("库存释放参数、键类型或库存损坏，orderId={}，userId={}，activityId={}，reason={}，需人工核对",
                        message.orderId(), message.userId(), message.activityId(), message.reason());
                throw new IllegalStateException("库存释放需人工核对订单 " + message.orderId());
            }


        }

    }
    /** 活动缓存缺失：已过保留期属自然过期可跳过，未过保留期则告警并交给重试/死信核对。 */
    private void handleActivityMissing(OrderCancelMessage message) {
        SeckillActivity activity = activities.selectById(message.activityId());
        LocalDateTime expiresAt = activity == null || activity.getEndTime() == null
                ? null : activity.getEndTime().plus(seckillProperties.retention());
        if (expiresAt != null && expiresAt.isBefore(LocalDateTime.now())) {
            log.warn("活动 {} 缓存已过保留期，订单 {} 释放消息跳过，不重建缓存，userId={}，reason={}",
                    message.activityId(), message.orderId(), message.userId(), message.reason());
            return;
        }
        log.error("活动 {} 缓存缺失且未过保留期，orderId={}，userId={}，reason={}，需人工核对",
                message.activityId(), message.orderId(), message.userId(), message.reason());
        throw new IllegalStateException("活动 " + message.activityId() + " 缓存缺失，需人工核对");
    }
}
