package com.seckill.service.impl;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.seckill.config.LoginProperties;
import com.seckill.dto.LoginFormDTO;
import com.seckill.entity.User;
import com.seckill.mapper.UserMapper;
import com.seckill.service.IUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements IUserService {
    private static final SecureRandom RANDOM = new SecureRandom();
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
    private final UserMapper users;
    private final StringRedisTemplate redis;
    private final LoginProperties properties;

    @Override
    public void sendCode(String phone) {
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1000000));
        redis.opsForValue().set(LoginProperties.CODE_KEY + phone, code, properties.codeTtl());
    }

    @Override
    public String login(LoginFormDTO form) {
        Long verified = redis.execute(VERIFY, List.of(LoginProperties.CODE_KEY + form.phone()), form.code());
        if (!Long.valueOf(1).equals(verified)) {
            throw new IllegalArgumentException("验证码无效");
        }
        User user = findOrRegister(form.phone());
        String token = IdUtil.simpleUUID();
        redis.execute(SAVE_SESSION, List.of(LoginProperties.TOKEN_KEY + token),
                user.getId().toString(), user.getNickName(), user.getIcon(), Long.toString(properties.tokenTtl().toMillis()));
        return token;
    }

    /** 并发注册由手机号唯一索引裁决，冲突时只回查同一手机号。 */
    private User findOrRegister(String phone) {
        User existing = findUser(phone);
        if (existing != null) {
            return existing;
        }
        User user = new User().setPhone(phone).setNickName("用户_" + RandomUtil.randomString(10));
        try {
            users.insert(user);
            return user;
        } catch (DuplicateKeyException exception) {
            User registered = findUser(phone);
            if (registered == null) {
                throw exception;
            }
            return registered;
        }
    }

    private User findUser(String phone) {
        return users.selectOne(Wrappers.<User>lambdaQuery()
                .select(User::getId, User::getNickName, User::getIcon)
                .eq(User::getPhone, phone));
    }
}
