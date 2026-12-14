package com.seckill.interceptor;

import cn.hutool.core.bean.BeanUtil;
import com.seckill.config.LoginProperties;
import com.seckill.dto.UserDTO;
import com.seckill.utils.UserHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
@RequiredArgsConstructor
public class RefreshInterceptor implements HandlerInterceptor {
    private final StringRedisTemplate redis;
    private final LoginProperties properties;

    /** 只恢复有效会话，匿名请求交给后续拦截器判断。 */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String token = request.getHeader("authorization");
        if (token == null || !token.matches("[0-9a-f]{32}")) {
            return true;
        }
        String key = LoginProperties.TOKEN_KEY + token;
        var fields = redis.opsForHash().entries(key);
        if (!fields.isEmpty() && Boolean.TRUE.equals(redis.expire(key, properties.tokenTtl()))) {
            UserHolder.saveUser(BeanUtil.fillBeanWithMap(fields, new UserDTO(), false));
        }
        return true;
    }

    /** 容器线程会被复用，请求结束后必须清理用户上下文。 */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserHolder.removeUser();
    }
}
