package com.seckill.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.time.Duration;

/** 验证码与登录会话的有效期，登录和续期共用同一配置。 */
@ConfigurationProperties("seckill.login")
public record LoginProperties(Duration codeTtl, Duration tokenTtl) {
    public static final String CODE_KEY = "seckill:code:";
    public static final String TOKEN_KEY = "seckill:token:";
}
