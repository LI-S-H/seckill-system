package com.seckill.dto.internal;

/** 下单时按活动读取的商品编号和单件秒杀价（分）。 */
public record OrderTerms(long productId, int seckillPrice) {
}
