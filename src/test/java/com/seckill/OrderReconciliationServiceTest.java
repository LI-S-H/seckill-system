package com.seckill;

import com.seckill.dto.internal.FailedOrder;
import com.seckill.entity.SeckillActivity;
import com.seckill.entity.SeckillOrder;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.redis.OrderCompensationRedis;
import com.seckill.service.OrderReconciliationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class OrderReconciliationServiceTest {
    private final SeckillOrderMapper orders = mock(SeckillOrderMapper.class);
    private final ActivityMapper activities = mock(ActivityMapper.class);
    private final OrderCompensationRedis script = mock(OrderCompensationRedis.class);
    private final OrderReconciliationService service = new OrderReconciliationService(orders, activities, script);
    private final FailedOrder failed = new FailedOrder(new OrderCreateMessage(900001, 1001, 2001), 100);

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
        service.reconcileOrder(failed, null, activity());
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
        assertThatThrownBy(() -> service.reconcileOrder(failed, null, wrong)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.reconcileOrder(failed, null, null)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(orders, script);
    }

    @Test
    void unresolvedConflictKeepsFailedRecord() {
        when(orders.insert(any(SeckillOrder.class))).thenThrow(new DuplicateKeyException("主键冲突"));
        assertThatThrownBy(() -> service.reconcileOrder(failed, null, activity()))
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
            assertThatThrownBy(() -> service.reconcileOrder(failed, order, null))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(script, orders);
    }

    @Test
    void batchQueriesOnceAndContinuesAfterOneOrderFails() {
        var second = new FailedOrder(new OrderCreateMessage(900002, 1002, 2002), 100);
        when(orders.findForReconciliation(anySet())).thenReturn(List.of(existing(5)));
        when(activities.selectByIds(Set.of(1002L))).thenReturn(List.of());
        when(script.execute(failed)).thenReturn(OrderCompensationRedis.Result.RESTORED);

        assertThatCode(() -> service.reconcileBatch(Set.of(failed, second))).doesNotThrowAnyException();

        verify(orders).findForReconciliation(Set.of(900001L, 900002L));
        verify(activities).selectByIds(Set.of(1002L));
        verify(script).execute(failed);
        verify(script, never()).execute(second);
        verifyNoMoreInteractions(script);
    }

    @Test
    void batchSkipsDuplicateOrderIdsAndKeepsRecords() {
        var repeated = new FailedOrder(new OrderCreateMessage(900001, 1001, 2001), 200);
        when(orders.findForReconciliation(Set.of(900001L))).thenReturn(List.of());

        assertThatCode(() -> service.reconcileBatch(Set.of(failed, repeated))).doesNotThrowAnyException();

        verify(orders).findForReconciliation(Set.of(900001L));
        verifyNoInteractions(activities, script);
    }

    @Test
    void batchQueryFailureLeavesAllRecordsForNextRound() {
        when(orders.findForReconciliation(anySet())).thenThrow(new IllegalStateException("模拟数据库异常"));

        assertThatCode(() -> service.reconcileBatch(Set.of(failed))).doesNotThrowAnyException();

        verify(orders).findForReconciliation(Set.of(900001L));
        verifyNoInteractions(activities, script);
    }
}
