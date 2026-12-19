package com.seckill.mq.producer;

import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.redis.PendingOrderRedis;
import com.seckill.redis.OrderReservationRedis;
import com.seckill.service.SeckillService;
import com.seckill.redis.RedisIdWorker;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.messaging.Message;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class OrderCreateProducerCallbackTest {
    private final RocketMQTemplate mq = mock(RocketMQTemplate.class);
    private final PendingOrderRedis pending = mock(PendingOrderRedis.class);
    private final OrderCreateProducer producer = new OrderCreateProducer(mq, pending);
    private final OrderCreateMessage order = new OrderCreateMessage(91, 1, 2);

    @BeforeEach
    void configureTopic() {
        ReflectionTestUtils.setField(producer, "topic", "test");
    }

    private SendCallback submit() {
        producer.send(order);
        var callback = ArgumentCaptor.forClass(SendCallback.class);
        verify(mq).asyncSend(eq("test"), any(Message.class), callback.capture());
        verifyNoInteractions(pending);
        return callback.getValue();
    }

    private SendResult result(SendStatus status) {
        SendResult result = new SendResult();
        result.setSendStatus(status);
        return result;
    }

    @ParameterizedTest
    @EnumSource(value = SendStatus.class, mode = EnumSource.Mode.EXCLUDE, names = "SEND_OK")
    void retainsPendingAndLogsActualStatus(SendStatus status, CapturedOutput output) {
        submit().onSuccess(result(status));
        verifyNoInteractions(pending);
        assertThat(output.getAll()).contains(status.name(), "91").doesNotContain("发送成功");
    }

    @Test
    void removesOnlyConfirmedOrder() {
        submit().onSuccess(result(SendStatus.SEND_OK));
        verify(pending).remove(order);
    }

    @Test
    void recordsRedisFailureInsideCallback(CapturedOutput output) {
        doThrow(new IllegalStateException()).when(pending).remove(order);
        submit().onSuccess(result(SendStatus.SEND_OK));
        assertThat(output.getAll()).contains("清除待投递记录失败", "91");
    }

    @Test
    void retainsPendingOnCallbackFailure(CapturedOutput output) {
        submit().onException(new IllegalStateException());
        verifyNoInteractions(pending);
        assertThat(output.getAll()).contains("异步投递失败", "91");
    }

    @Test
    void retainsPendingOnSubmissionFailure(CapturedOutput output) {
        doThrow(new IllegalStateException()).when(mq)
                .asyncSend(eq("test"), any(Message.class), any(SendCallback.class));
        producer.send(order);
        verifyNoInteractions(pending);
        assertThat(output.getAll()).contains("提交发送任务失败", "91");
    }

    @Test
    void duplicateReturnsOriginalReceiptWithoutResending() {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("producer", producer);
        var ids = mock(RedisIdWorker.class);
        var script = mock(OrderReservationRedis.class);
        var service = new SeckillService(ids, script, beans.getBeanProvider(OrderCreateProducer.class));
        when(ids.nextId("order")).thenReturn(91L, 92L);
        doReturn(List.of(0L, "91")).when(script).execute(1, 2, 91);
        doReturn(List.of(4L, "91")).when(script).execute(1, 2, 92);
        var first = service.reserve(1, 2);
        assertThat(first).isEqualTo(new SeckillService.Receipt("91", "PROCESSING"));
        verify(mq).asyncSend(eq("test"), argThat((Message<?> m) -> order.equals(m.getPayload())),
                any(SendCallback.class));
        assertThat(service.reserve(1, 2)).isEqualTo(first);
        verifyNoMoreInteractions(mq);
    }
}
