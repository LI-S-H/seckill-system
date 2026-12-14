package com.seckill;

import com.seckill.config.SeckillProperties;
import com.seckill.service.ReservationScript;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class ReservationScriptTest {
    @Autowired ReservationScript script;

    @Test
    void groupsKeysByActivityInLuaOrder() {
        assertThat(SeckillProperties.keys(1001)).containsExactly(
                "seckill:activity:{1001}", "seckill:buyers:{1001}", "seckill:pending:{1001}");
    }

    @Test
    void loadsScriptForMissingActivity() {

        List<?> result = script.execute(-1, 2001, 9007199254740993L);
        assertThat(result).isEqualTo(List.of(1L));
    }
}
