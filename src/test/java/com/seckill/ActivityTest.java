package com.seckill;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.transaction.annotation.Propagation;
import java.time.Instant;
import java.time.LocalDateTime;
import com.seckill.dto.response.ActivityDetail;
import static org.assertj.core.api.Assertions.assertThat;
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
import java.util.concurrent.ThreadLocalRandom;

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
    @EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void separateActivitiesCanShareAllFieldsAndPublishOnlyOnce() throws Exception {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
        String token = session(80002);
        long product = create("/admin/products", token, PRODUCT);
        String body = ACTIVITY.formatted(product);
        long first = create("/admin/activities", token, body);
        long second = create("/admin/activities", token, body);
        org.assertj.core.api.Assertions.assertThat(second).isNotEqualTo(first);
        mvc.perform(get("/activities/" + first).header("authorization", token))
                .andExpect(status().isNotFound());
        String path = "/admin/activities/" + first + "/publish";
        String key = "seckill:activity:{" + first + "}";
        mvc.perform(post(path).header("authorization", token)).andExpect(status().isOk());
        String index = "seckill:activities";
        double end = Instant.parse("2099-01-01T03:00:00Z").toEpochMilli();
        assertThat(redis.opsForZSet().score(index, Long.toString(first))).isEqualTo(end);
        assertThat(redis.opsForZSet().score(index, Long.toString(second))).isNull();
        var hash = redis.<String, String>opsForHash();
        assertThat(hash.entries(key)).hasSize(3)
                .containsEntry("stock", "10")
                .containsEntry("beginTime", Long.toString(Instant.parse("2099-01-01T02:00:00Z").toEpochMilli()))
                .containsEntry("endTime", Long.toString(Instant.parse("2099-01-01T03:00:00Z").toEpochMilli()));
        long expires = Instant.parse("2099-01-02T03:00:00Z").getEpochSecond();
        assertThat(redis.getExpire(key) + Instant.now().getEpochSecond()).isBetween(expires - 2, expires + 2);
        assertThat(redis.hasKey("seckill:buyers:{" + first + "}")).isFalse();
        assertThat(redis.hasKey("seckill:pending:{" + first + "}")).isFalse();
        hash.increment(key, "stock", -3);
        redis.opsForZSet().remove(index, Long.toString(first));
        mvc.perform(post(path).header("authorization", token)).andExpect(status().isOk());
        assertThat(redis.opsForZSet().score(index, Long.toString(first))).isEqualTo(end);
        mvc.perform(get("/activities/" + first).header("authorization", token))
                .andExpect(jsonPath("$.data.phase").value("NOT_STARTED"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stock").value(7))
                .andExpect(jsonPath("$.data.status").value(1));
        mvc.perform(get("/activities/" + second).header("authorization", token))
                .andExpect(status().isNotFound());
        mvc.perform(post("/admin/activities/" + second + "/publish").header("authorization", token))
                .andExpect(status().isOk());
        assertThat(hash.get("seckill:activity:{" + second + "}", "stock")).isEqualTo("10");
        assertThat(hash.get(key, "stock")).isEqualTo("7");
        String preparing = "seckill:preparing:{" + first + "}";
        // 模拟数据库已提交、临时键还未切换为正式键的窗口。
        redis.rename(key, preparing);
        mvc.perform(post(path).header("authorization", token)).andExpect(status().isOk());
        assertThat(hash.get(key, "stock")).isEqualTo("7");
        assertThat(redis.hasKey(preparing)).isFalse();
        redis.expire(key, Duration.ZERO);
        mvc.perform(post(path).header("authorization", token)).andExpect(status().isServiceUnavailable());
        mvc.perform(get("/activities/" + first).header("authorization", token))
                .andExpect(status().isServiceUnavailable());
        assertThat(redis.hasKey(key)).isFalse();
        redis.opsForValue().set("seckill:stock:{" + first + "}", "4", Duration.ofSeconds(30));
        mvc.perform(get("/activities/" + first).header("authorization", token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.stock").value(4));
        mvc.perform(post(path).header("authorization", token)).andExpect(status().isServiceUnavailable());
        hash.put(key, "stock", "4");
        mvc.perform(post(path).header("authorization", token)).andExpect(status().isServiceUnavailable());
        hash.put(key, "stock", "oops");
        mvc.perform(get("/activities/" + first).header("authorization", token))
                .andExpect(status().isServiceUnavailable());
        redis.opsForValue().set(key, "wrong-type", Duration.ofSeconds(30));
        mvc.perform(get("/activities/" + first).header("authorization", token))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void draftDoesNotBecomeBuyableInsideUncommittedTransaction() throws Exception {
        String token = session(80004);
        long product = create("/admin/products", token, PRODUCT);
        long id = create("/admin/activities", token, ACTIVITY.formatted(product));
        mvc.perform(post("/admin/activities/" + id + "/publish").header("authorization", token))
                .andExpect(status().isOk());
        assertThat(redis.hasKey("seckill:activity:{" + id + "}")).isFalse();
        assertThat(redis.opsForZSet().score("seckill:activities", Long.toString(id))).isNull();
    }

    @Test
    void phaseIncludesStartAndExcludesEnd() {
        LocalDateTime begin = LocalDateTime.of(2026, 1, 1, 10, 0);
        ActivityDetail activity = new ActivityDetail();
        activity.setBeginTime(begin);
        activity.setEndTime(begin.plusHours(1));
        assertThat(activity.phaseAt(begin.minusNanos(1))).isEqualTo(ActivityDetail.Phase.NOT_STARTED);
        assertThat(activity.phaseAt(begin)).isEqualTo(ActivityDetail.Phase.RUNNING);
        assertThat(activity.phaseAt(begin.plusHours(1))).isEqualTo(ActivityDetail.Phase.ENDED);
    }

    @Test
    void seckillRequiresLoginAndRejectsMissingActivity() throws Exception {
        String url = "/activities/" + Long.MAX_VALUE + "/seckill";
        mvc.perform(post(url)).andExpect(status().isUnauthorized());
        String token = session(80005);
        mvc.perform(post("/activities/0/seckill").header("authorization", token))
                .andExpect(status().isBadRequest());
        mvc.perform(post(url).header("authorization", token))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorMsg").value("活动不存在或未就绪"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
    void invalidCacheDoesNotReserveStock() throws Exception {
        String token = session(80006);
        long id = ThreadLocalRandom.current().nextLong(1L << 40, 1L << 50);
        String key = "seckill:activity:{" + id + "}";
        String url = "/activities/" + id + "/seckill";
        long now = System.currentTimeMillis();
        var hash = redis.<String, String>opsForHash();
        assertThat(redis.hasKey(key)).isFalse();
        hash.put(key, "beginTime", Long.toString(now - 60000));
        hash.put(key, "endTime", Long.toString(now + 60000));
        assertThat(redis.getExpire(key)).isEqualTo(-1L);
        for (String stock : List.of("2", "-1", "1.5", "bad", "01", "1e2")) {
            hash.put(key, "stock", stock);
            if (!stock.equals("2")) {
                redis.expire(key, Duration.ofMinutes(5));
            }
            mvc.perform(post(url).header("authorization", token))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.errorMsg").value("秒杀缓存数据异常"));
            assertThat(hash.get(key, "stock")).isEqualTo(stock);
            assertThat(redis.hasKey("seckill:buyers:{" + id + "}")).isFalse();
            assertThat(redis.hasKey("seckill:pending:{" + id + "}")).isFalse();
        }
        hash.put(key, "stock", "0");
        mvc.perform(post(url).header("authorization", token))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errorMsg").value("库存不足"));
    }

    @Test
    void rejectsBadValues() throws Exception {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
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
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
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
