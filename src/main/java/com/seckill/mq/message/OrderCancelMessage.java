package com.seckill.mq.message;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.seckill.enums.OrderCancelReason;
import org.springframework.messaging.Message;

import java.io.IOException;

/**
 * 取消订单事务消息。半消息和提交后的库存释放消息共用同一结构。
 *
 * @param orderId 原订单号，JSON 中保持十进制字符串
 * @param activityId 订单所属活动编号
 * @param userId 下单用户编号
 * @param reason 取消来源，USER 或 TIMEOUT
 */
public record OrderCancelMessage(
        @JsonSerialize(using = ToStringSerializer.class)
        long orderId,
        long activityId,
        long userId,
        OrderCancelReason reason) {

    public OrderCancelMessage {
        if (orderId <= 0 || activityId <= 0 || userId <= 0) {
            throw new IllegalArgumentException("取消消息中的订单、活动和用户编号必须为正数");
        }
        if (reason == null) {
            throw new IllegalArgumentException("取消原因不能为空");
        }
    }

    /**
     * 解析 RocketMQ 事务监听器收到的 Spring 消息，支持 byte[]、String 和已反序列化对象。
     *
     * @param message 事务监听器收到的 Spring 消息
     * @param json 项目的 JSON 序列化器
     * @return 取消订单消息
     * @throws IllegalStateException 消息或消息体无法解析时抛出
     */
    public static OrderCancelMessage parse(Message<?> message, ObjectMapper json) {
        if (message == null) {
            throw new IllegalStateException("取消订单消息为空");
        }
        Object payload = message.getPayload();
        if (payload instanceof OrderCancelMessage order) {
            return order;
        }
        try {
            if (payload instanceof byte[] bytes) {
                return json.readValue(bytes, OrderCancelMessage.class);
            }
            if (payload instanceof String text) {
                return json.readValue(text, OrderCancelMessage.class);
            }
        } catch (IOException e) {
            throw new IllegalStateException("取消订单消息无法解析", e);
        }
        throw new IllegalStateException("不支持的取消订单消息类型 " + payload.getClass().getName());
    }
}
