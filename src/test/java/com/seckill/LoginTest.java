package com.seckill;

import com.seckill.utils.UserHolder;
import com.seckill.utils.RedisIdWorker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class LoginTest {
    @Autowired MockMvc mvc;
    @Autowired StringRedisTemplate redis;
    @Autowired ObjectMapper json;
    @Autowired RedisIdWorker ids;

    @Test
    void rejectsAnonymousUserAndInvalidPhone() throws Exception {
        mvc.perform(get("/user/me")).andExpect(status().isUnauthorized());
        mvc.perform(post("/user/code").param("phone","123")).andExpect(status().isBadRequest());
    }

    @Test
    void logsInOnceAndClearsThreadLocal() throws Exception {
        String phone = "13900000001";
        mvc.perform(post("/user/code").param("phone", phone)).andExpect(status().isOk());
        String key = "seckill:code:" + phone;
        String code = redis.opsForValue().get(key);
        assertThat(code).matches("[0-9]{6}");
        assertThat(redis.getExpire(key)).isBetween(1L, 60L);
        String body = json.writeValueAsString(Map.of("phone", phone, "code", code));
        String wrongCode = code.equals("000000") ? "111111" : "000000";
        String invalid = json.writeValueAsString(Map.of("phone", phone, "code", wrongCode));
        mvc.perform(post("/user/login").contentType("application/json").content(invalid))
                .andExpect(status().isBadRequest());
        String response = mvc.perform(post("/user/login").contentType("application/json").content(body))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = json.readTree(response).get("data").asText();
        assertThat(redis.getExpire("seckill:token:" + token, TimeUnit.SECONDS)).isBetween(1790L,1800L);
        // 只缩短本次生成的测试会话，验证续期不需要等待半小时。
        assertThat(redis.expire("seckill:token:" + token, Duration.ofSeconds(20))).isTrue();
        mvc.perform(get("/user/me").header("authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").isNumber()).andExpect(jsonPath("$.data.phone").doesNotExist());
        assertThat(redis.getExpire("seckill:token:" + token, TimeUnit.SECONDS)).isBetween(1790L, 1800L);
        assertThat(UserHolder.getUser()).isNull();
        mvc.perform(post("/user/login").contentType("application/json").content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void generatesDistinctOrderIds() {
        assertThat(IntStream.range(0, 200).parallel().mapToLong(i -> ids.nextId("test")).distinct().count())
                .isEqualTo(200);
    }
}
