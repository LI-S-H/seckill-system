package com.seckill.dto.internal;

import java.time.LocalDateTime;

/** 商品编号、单件秒杀价（分）和用于计算支付期限的数据库时间。 */
public record OrderTerms(long productId, int seckillPrice, LocalDateTime databaseTime) {
}
