package com.seckill.dto;

import jakarta.validation.constraints.*;

/** 商品名称最多 128 字，原价为正整数，单位分。 */
public record CreateProduct(@NotBlank @Size(max = 128) String name,
                            @NotNull @Positive Integer originalPrice) {
}
