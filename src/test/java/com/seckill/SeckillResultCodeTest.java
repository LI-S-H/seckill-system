package com.seckill;

import com.seckill.enums.SeckillResultCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SeckillResultCodeTest {
    @Test
    void keepsLuaCodesStableAndDistinct() {
        assertThat(SeckillResultCode.values()).extracting(SeckillResultCode::getCode)
                .doesNotHaveDuplicates();
        assertThat(SeckillResultCode.SUCCESS.getCode()).isZero();
        assertThat(SeckillResultCode.ACTIVITY_UNAVAILABLE.getCode()).isEqualTo(1);
        assertThat(SeckillResultCode.NOT_STARTED.getCode()).isEqualTo(2);
        assertThat(SeckillResultCode.ENDED.getCode()).isEqualTo(3);
        assertThat(SeckillResultCode.DUPLICATE.getCode()).isEqualTo(4);
        assertThat(SeckillResultCode.SOLD_OUT.getCode()).isEqualTo(5);
        assertThat(SeckillResultCode.fromCode(6)).isEqualTo(SeckillResultCode.CACHE_ERROR);
    }
}
