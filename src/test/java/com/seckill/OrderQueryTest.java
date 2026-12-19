package com.seckill;

import com.seckill.mq.message.SeckillOrderMessage;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.redis.RedisIdWorker;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class OrderQueryTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired RedisIdWorker ids;
    @Autowired ActivityMapper activities;
    @Autowired SeckillOrderMapper orders;

    @Test
    void conflictLookupIncludesCancelledOrdersAndPreservesIdOrder() {
        long id = ids.nextId("test");
        // JDBC 写入不会刷新同一事务中的 MyBatis 一级缓存，缺失场景使用独立订单号。
        assertThat(orders.findIdentity(ids.nextId("test"))).isEmpty();
        jdbc.update("""
                INSERT INTO tb_seckill_order(id, user_id, activity_id, product_id, amount, status, expire_time)
                VALUES (?, 80101, 7001, 123, 9900, 4, NOW())
                """, id);
        assertThat(orders.findIdentity(id)).contains(new SeckillOrderMessage(id, 7001, 80101));
    }
    @Autowired ObjectMapper json;

    private String session(long userId) {
        String token = UUID.randomUUID().toString().replace("-", "");
        String key = "seckill:token:" + token;
        redis.opsForHash().put(key, "id", Long.toString(userId));
        redis.expire(key, Duration.ofMinutes(2));
        return token;
    }

    @Test
    void resolvesPriceByActivityWithoutPassingStockOrAmount() throws Exception {
        long id = ids.nextId("test");
        jdbc.update("""
                INSERT INTO tb_seckill_activity
                (product_id, title, seckill_price, initial_stock, stock, begin_time, end_time, status)
                VALUES (123, '测试活动', 9900, 100, 0, NOW(), DATE_ADD(NOW(), INTERVAL 1 HOUR), 1)
                """);
        long activityId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        var message = new SeckillOrderMessage(id, activityId, 80101L);
        assertThat(json.valueToTree(message).size()).isEqualTo(3);
        assertThat(json.readValue(json.writeValueAsString(message), SeckillOrderMessage.class)).isEqualTo(message);
        var terms = activities.findOrderTerms(message.activityId());
        assertThat(terms.productId()).isEqualTo(123);
        assertThat(terms.seckillPrice()).isEqualTo(9900);
    }

    @Test
    void onlyOwnerCanReadOrder() throws Exception {
        long id = ids.nextId("test");
        jdbc.update("""
                INSERT INTO tb_seckill_order(id, user_id, activity_id, product_id, amount, expire_time)
                VALUES (?, 80101, ?, 123, 9900, DATE_ADD(NOW(), INTERVAL 15 MINUTE))
                """, id, id);
        String url = "/orders/" + id;
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get(url).header("authorization", session(80102))).andExpect(status().isNotFound());
        mvc.perform(get(url).header("authorization", session(80101)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.orderId").value(Long.toString(id)))
                .andExpect(jsonPath("$.data.amount").value(9900)).andExpect(jsonPath("$.data.status").value(1));
    }

    @Test
    void rejectsInvalidOrderId() throws Exception {
        mvc.perform(get("/orders/0").header("authorization", session(80101)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void payAndCancelRequireLoginAndPositiveOrderId() throws Exception {
        mvc.perform(post("/orders/1/pay")).andExpect(status().isUnauthorized());
        mvc.perform(post("/orders/1/cancel")).andExpect(status().isUnauthorized());
        String token = session(80101);
        for (String action : List.of("pay", "cancel")) {
            mvc.perform(post("/orders/0/" + action).header("authorization", token))
                    .andExpect(status().isBadRequest());
            mvc.perform(post("/orders/abc/" + action).header("authorization", token))
                    .andExpect(status().isBadRequest());
        }
    }
}
