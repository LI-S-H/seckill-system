package com.seckill;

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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ActivityTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired ObjectMapper json;

    private String session(long id) {
        String token = UUID.randomUUID().toString().replace("-", "");
        String key = "seckill:token:" + token;
        redis.opsForHash().put(key, "id", Long.toString(id));
        redis.expire(key, Duration.ofMinutes(2));
        return token;
    }

    private static final String PRODUCT = """
            {"name":"测试耳机","originalPrice":29900}
            """;
    private static final String ACTIVITY = """
            {"productId":%d,"title":"测试活动","stock":10,"seckillPrice":9900,
             "beginTime":"2099-01-01 10:00:00","endTime":"2099-01-01 11:00:00"}
            """;

    @Test
    void requiresLogin() throws Exception {
        mvc.perform(post("/admin/products").contentType("application/json").content(PRODUCT))
                .andExpect(status().isUnauthorized());

    }

    private long create(String path, String token, String body) throws Exception {
        var response = mvc.perform(post(path).header("authorization", token)
                .contentType("application/json").content(body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true)).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).get("data").asLong();
    }

    @Test
    void separateActivitiesCanShareAllFieldsAndPublishOnlyOnce() throws Exception {
        String token = session(80002);
        long product = create("/admin/products", token, PRODUCT);
        String body = ACTIVITY.formatted(product);
        long first = create("/admin/activities", token, body);
        long second = create("/admin/activities", token, body);
        org.assertj.core.api.Assertions.assertThat(second).isNotEqualTo(first);
        mvc.perform(get("/activities/" + first).header("authorization", token))
                .andExpect(status().isNotFound());
        String path = "/admin/activities/" + first + "/publish";
        String key = "seckill:stock:{" + first + "}";
        mvc.perform(post(path).header("authorization", token)).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(redis.opsForValue().get(key)).isEqualTo("10");
        // 仅修改本次事务创建的测试活动，短期过期，模拟已抢走三件。
        redis.opsForValue().set(key, "7", Duration.ofMinutes(1));
        mvc.perform(post(path).header("authorization", token)).andExpect(status().isOk());
        mvc.perform(get("/activities/" + first).header("authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stock").value(7))
                .andExpect(jsonPath("$.data.status").value(1));
        mvc.perform(get("/activities/" + second).header("authorization", token))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsBadValues() throws Exception {
        String token = session(80002);
        long id = create("/admin/products", token, PRODUCT);
        String body = ACTIVITY.formatted(id);
        for (String invalid : List.of(body.replace("9900","30000"), body.replace("9900","99.5"),
                body.replace("11:00:00","09:00:00"), body.replace(":10,",":0,"), body.replace(":10,",":2.5,"))) {
            mvc.perform(post("/admin/activities").header("authorization",token)
                    .contentType("application/json").content(invalid)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void returnsInsertedIds() throws Exception {
        String token = session(80002);
        long productId = create("/admin/products", token, PRODUCT);
        long activityId = create("/admin/activities", token, ACTIVITY.formatted(productId));
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(a.id) FROM tb_seckill_activity a
                JOIN tb_product p ON a.product_id = p.id
                WHERE a.id = ? AND p.id = ? AND p.name = '测试耳机' AND p.original_price = 29900
                  AND a.status = 0 AND a.initial_stock = 10 AND a.stock = 10 AND a.seckill_price = 9900
                """, Integer.class, activityId, productId);
        org.assertj.core.api.Assertions.assertThat(count).isEqualTo(1);
    }
}
