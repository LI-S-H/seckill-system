package com.seckill.config;

import com.seckill.interceptor.LoginInterceptor;
import com.seckill.interceptor.RefreshInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@RequiredArgsConstructor
@EnableConfigurationProperties({LoginProperties.class, SeckillProperties.class, OrderProperties.class})
public class WebConfig implements WebMvcConfigurer {
    private final RefreshInterceptor refresh;
    private final LoginInterceptor login;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(refresh).order(0);
        registry.addInterceptor(login).excludePathPatterns("/user/code", "/user/login", "/error").order(1);
    }
}
