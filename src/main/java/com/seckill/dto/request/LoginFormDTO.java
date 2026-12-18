package com.seckill.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** 手机号与六位一次性验证码，均为必填字符串。 */
public record LoginFormDTO(
        @NotNull @Pattern(regexp = "1[3-9][0-9]{9}") String phone,
        @NotNull @Pattern(regexp = "[0-9]{6}") String code) {
}
