package com.seckill.controller;

import com.seckill.dto.request.LoginFormDTO;
import com.seckill.result.Result;
import com.seckill.service.UserService;
import com.seckill.utils.UserHolder;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/user")
@RequiredArgsConstructor
public class UserController {
    private final UserService users;

    /** 为手机号生成开发验证码，响应不包含验证码。 */
    @PostMapping("/code")
    public Result sendCode(@RequestParam("phone") @Pattern(regexp = "1[3-9][0-9]{9}") String phone) {
        users.sendCode(phone);
        return Result.ok();
    }

    /** 校验手机号和一次性验证码，返回 authorization 请求头使用的令牌。 */
    @PostMapping("/login")
    public Result login(@Valid @RequestBody LoginFormDTO form) {
        return Result.ok(users.login(form));
    }

    /** 返回当前会话的用户编号、昵称和头像。 */
    @GetMapping("/me")
    public Result me() {
        return Result.ok(UserHolder.getUser());
    }
}
