package com.seckill.interceptor;

import com.seckill.redis.LoginRedis;
import com.seckill.utils.UserHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

@Component
@RequiredArgsConstructor
public class RefreshInterceptor implements HandlerInterceptor {
    private final LoginRedis loginRedis;

    /** 只恢复有效会话，匿名请求交给后续拦截器判断。 */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String token = request.getHeader("authorization");
        if (token == null || !token.matches("[0-9a-f]{32}")) {
            return true;
        }
        var user = loginRedis.findSession(token);
        if (user != null) {
            UserHolder.saveUser(user);
        }
        return true;
    }

    /** 容器线程会被复用，请求结束后必须清理用户上下文。 */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        UserHolder.removeUser();
    }
}
