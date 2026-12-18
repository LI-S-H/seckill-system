package com.seckill.redis;

import cn.hutool.core.bean.BeanUtil;
import com.seckill.config.LoginProperties;
import com.seckill.dto.response.UserDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/** 验证码、登录会话相关的 Redis 操作和原子脚本。 */
@Component
@RequiredArgsConstructor
public class LoginRedis {
    // 校验和失效必须原子完成，错误验证码不能消耗正确验证码。
    private static final DefaultRedisScript<Long> VERIFY = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """, Long.class);
    private static final DefaultRedisScript<Long> SAVE_SESSION = new DefaultRedisScript<>("""
            redis.call('HSET', KEYS[1], 'id', ARGV[1], 'nickName', ARGV[2], 'icon', ARGV[3])
            return redis.call('PEXPIRE', KEYS[1], ARGV[4])
            """, Long.class);

    private final StringRedisTemplate redis;
    private final LoginProperties properties;

    /** 保存手机号对应的一次性验证码。 */
    public void saveCode(String phone, String code) {
        redis.opsForValue().set(RedisKeys.loginCode(phone), code, properties.codeTtl());
    }

    /** 原子校验并消费验证码。 */
    public boolean verifyCode(String phone, String code) {
        Long verified = redis.execute(VERIFY, List.of(RedisKeys.loginCode(phone)), code);
        return Long.valueOf(1).equals(verified);
    }

    /** 保存登录会话并刷新有效期。 */
    public void saveSession(String token, long userId, String nickName, String icon) {
        redis.execute(SAVE_SESSION, List.of(RedisKeys.loginToken(token)),
                Long.toString(userId), nickName, icon,
                Long.toString(properties.tokenTtl().toMillis()));
    }

    /**
     * 恢复有效会话并续期，令牌不存在或已过期时返回 null。
     *
     * @param token 请求头携带的登录令牌
     * @return 会话用户信息，无效会话返回 null
     */
    public UserDTO findSession(String token) {
        String key = RedisKeys.loginToken(token);
        var fields = redis.opsForHash().entries(key);
        if (!fields.isEmpty() && Boolean.TRUE.equals(redis.expire(key, properties.tokenTtl()))) {
            return BeanUtil.fillBeanWithMap(fields, new UserDTO(), false);
        }
        return null;
    }
}
