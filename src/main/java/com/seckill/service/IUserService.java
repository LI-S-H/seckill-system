package com.seckill.service;

import com.seckill.dto.LoginFormDTO;

public interface IUserService {
    /** 在开发环境为已校验的手机号生成限时验证码。 */
    void sendCode(String phone);

    /** 使用手机号和验证码登录，首次登录自动注册并返回令牌。 */
    String login(LoginFormDTO form);
}
