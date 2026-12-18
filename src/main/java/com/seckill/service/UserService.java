package com.seckill.service;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.seckill.dto.request.LoginFormDTO;
import com.seckill.entity.User;
import com.seckill.mapper.UserMapper;
import com.seckill.redis.LoginRedis;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class UserService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final UserMapper users;
    private final LoginRedis loginRedis;

    /** 在开发环境为已校验的手机号生成限时验证码。 */
    public void sendCode(String phone) {
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1000000));
        loginRedis.saveCode(phone, code);
    }

    /** 使用手机号和验证码登录，首次登录自动注册并返回令牌。 */
    public String login(LoginFormDTO form) {
        if (!loginRedis.verifyCode(form.phone(), form.code())) {
            throw new IllegalArgumentException("验证码无效");
        }
        User user = findOrRegister(form.phone());
        String token = IdUtil.simpleUUID();
        loginRedis.saveSession(token, user.getId(), user.getNickName(), user.getIcon());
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
