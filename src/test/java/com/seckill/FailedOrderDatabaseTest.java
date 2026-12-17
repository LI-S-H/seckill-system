package com.seckill;

import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderStatus;
import com.seckill.mapper.SeckillOrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;

@ActiveProfiles("test")
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "SECKILL_ORDER_TEST", matches = "true")
class FailedOrderDatabaseTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired SeckillOrderMapper orders;

    @Test
    void failureOccupiesOrderIdButAllowsRepurchase() {
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("seckill_order_test");
        String insert = """
                INSERT INTO tb_seckill_order (id,user_id,activity_id,product_id,amount,status,expire_time)
                VALUES (?,91,92,93,100,?,NOW())
                """;
        jdbc.update(insert, 83001, OrderStatus.FAILED.getCode());
        jdbc.update(insert, 83002, 1);
        assertThatThrownBy(() -> jdbc.update(insert, 83001, 5)).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update(insert, 83003, 2)).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update(insert, 83004, 3)).rootCause()
                .isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getErrorCode()).isEqualTo(3819));
        assertThat(orders.findForReconciliation(Set.of(83001L, 83002L, 83003L)))
                .extracting(SeckillOrder::getId, SeckillOrder::getUserId, SeckillOrder::getActivityId, SeckillOrder::getStatus)
                .containsExactlyInAnyOrder(tuple(83001L, 91L, 92L, 5), tuple(83002L, 91L, 92L, 1));
    }
}
