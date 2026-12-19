package com.seckill.mq.producer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.redis.PendingOrderRedis;
import com.seckill.redis.RedisKeys;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class OrderCreateProducerTest {
    @Autowired PendingOrderRedis pending;
    @Autowired StringRedisTemplate redis;
    @Autowired ObjectMapper json;

    @Test
    void preservesLargeOrderIdAndBusinessKey() throws Exception {
        var order = new OrderCreateMessage(9007199254740993L, 1001, 2001);
        var message = OrderCreateProducer.buildMessage(order);
        assertThat(message.getHeaders().get(RocketMQHeaders.KEYS)).isEqualTo("9007199254740993");
        byte[] payload = json.writeValueAsBytes(message.getPayload());
        var tree = json.readTree(payload);
        assertThat(tree.size()).isEqualTo(3);
        assertThat(tree.get("orderId").isTextual()).isTrue();
        assertThat(json.readValue(payload, OrderCreateMessage.class)).isEqualTo(order);
    }

    @Test
    void lateAcknowledgementOnlyRemovesOriginalMember() {
        long id = ThreadLocalRandom.current().nextLong(1L << 40, 1L << 50);
        String key = RedisKeys.pending(id);
        assertThat(redis.hasKey(key)).isFalse();
        redis.opsForZSet().add(key, "2001:900001", 1);
        redis.expire(key, Duration.ofMinutes(1));
        redis.opsForZSet().add(key, "2001:900002", 2);
        var order = new OrderCreateMessage(900001, id, 2001);
        pending.remove(order);
        pending.remove(order);
        assertThat(redis.opsForZSet().range(key, 0, -1)).containsExactly("2001:900002");
    }
}
