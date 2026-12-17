package com.seckill;

import com.seckill.dto.FailedOrder;
import com.seckill.dto.SeckillOrderMessage;
import com.seckill.entity.SeckillActivity;
import com.seckill.entity.SeckillOrder;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.service.CompensationScript;
import com.seckill.service.FailedOrderHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class FailedOrderHandlerTest {
    private final SeckillOrderMapper orders = mock(SeckillOrderMapper.class);
    private final CompensationScript script = mock(CompensationScript.class);
    private final FailedOrderHandler handler = new FailedOrderHandler(orders, script);
    private final FailedOrder failed = new FailedOrder(new SeckillOrderMessage(900001, 1001, 2001), 100);

    private SeckillOrder existing(int status) {
        var order = new SeckillOrder();
        order.setId(900001L);
        order.setUserId(2001L);
        order.setActivityId(1001L);
        order.setStatus(status);
        return order;
    }

    private SeckillActivity activity() {
        var activity = new SeckillActivity();
        activity.setId(1001L);
        activity.setProductId(88L);
        activity.setSeckillPrice(100);
        activity.setEndTime(LocalDateTime.now());
        return activity;
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 5})
    void conflictRechecksCommittedOrderBeforeChoosingAction(int status) {
        when(orders.insert(any(SeckillOrder.class))).thenThrow(new DuplicateKeyException("主键冲突"));
        when(orders.selectById(900001L)).thenReturn(existing(status));
        handler.reconcile(failed, null, activity());
        if (status == 5) {
            verify(script).execute(failed);
        } else {
            verify(script).clearConfirmed(failed);
        }
        verifyNoMoreInteractions(script);
    }

    @Test
    void missingOrMismatchedActivityCannotCreateFailedOrder() {
        var wrong = activity();
        wrong.setId(1002L);
        assertThatThrownBy(() -> handler.reconcile(failed, null, wrong)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> handler.reconcile(failed, null, null)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(orders, script);
    }

    @Test
    void unresolvedConflictKeepsFailedRecord() {
        when(orders.insert(any(SeckillOrder.class))).thenThrow(new DuplicateKeyException("主键冲突"));
        assertThatThrownBy(() -> handler.reconcile(failed, null, activity()))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(script);
    }

    @Test
    void inconsistentIdentityOrUnknownStatusKeepsFailedRecord() {
        var wrongUser = existing(5);
        wrongUser.setUserId(2002L);
        var wrongActivity = existing(1);
        wrongActivity.setActivityId(1002L);
        var wrongId = existing(5);
        wrongId.setId(900002L);
        for (var order : List.of(wrongUser, wrongActivity, wrongId, existing(3))) {
            assertThatThrownBy(() -> handler.reconcile(failed, order, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(script, orders);
    }
}
