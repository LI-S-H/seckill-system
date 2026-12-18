package com.seckill.dto.request;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.*;

import java.time.LocalDateTime;

/** 商品编号指向已上架商品。价格单位分，库存单位件，时间按北京时间精确到秒。 */
public record CreateActivity(@NotNull @Positive Long productId,
                             @NotBlank @Size(max = 128) String title,
                             @NotNull @Positive Integer seckillPrice,
                             @NotNull @Positive Integer stock,
                             @NotNull @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime beginTime,
                             @NotNull @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime) {
}
