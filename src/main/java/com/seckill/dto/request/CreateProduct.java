package com.seckill.dto.request;

import jakarta.validation.constraints.*;

/** 商品名称最长 128 字，原价为正整数，单位分。 */
public record CreateProduct(@NotBlank @Size(max = 128) String name,
                            @NotNull @Positive Integer originalPrice) {
}
