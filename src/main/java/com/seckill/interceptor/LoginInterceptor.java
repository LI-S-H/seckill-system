package com.seckill.interceptor;

import com.seckill.utils.UserHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;


/**
 * 登录拦截器
 */

@Component
public class LoginInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
       //判断ThreadLocal中是否有用户信息，如果没有，说明未登录，返回401状态码
        if (UserHolder.getUser() == null) {
            response.setStatus(401);
            return false;
        }
        //如果有，放行
        return true;
    }

}
