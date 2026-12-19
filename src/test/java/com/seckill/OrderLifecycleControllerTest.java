package com.seckill;

import com.seckill.controller.SeckillOrderController;
import com.seckill.dto.response.UserDTO;
import com.seckill.enums.OrderCancelReason;
import com.seckill.enums.OrderCancelResult;
import com.seckill.enums.OrderPayResult;
import com.seckill.handler.SeckillOrderHandler;
import com.seckill.service.SeckillOrderService;
import com.seckill.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class OrderLifecycleControllerTest {
    @Mock SeckillOrderService orders;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new SeckillOrderController(orders))
                .setControllerAdvice(new SeckillOrderHandler())
                .build();
        UserHolder.saveUser(new UserDTO(80101L, "测试用户", ""));
    }

    @AfterEach
    void tearDown() {
        UserHolder.removeUser();
    }

    @ParameterizedTest
    @CsvSource({
            "PAID,200,true",
            "ALREADY_PAID,200,true",
            "CANCELLED,409,false",
            "FAILED,409,false",
            "EXPIRED,409,false",
            "NOT_FOUND,404,false"
    })
    void mapsPayResultToHttpContract(OrderPayResult result, int expectedStatus, boolean success) throws Exception {
        when(orders.pay(1L, 80101L)).thenReturn(result);

        var response = mvc.perform(post("/orders/1/pay"))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.success").value(success));
        if (success) {
            response.andExpect(jsonPath("$.data").value(result.name()));
        } else {
            response.andExpect(jsonPath("$.errorMsg").isNotEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "CANCELLED,200,true",
            "ALREADY_CANCELLED,200,true",
            "PAID,409,false",
            "FAILED,409,false",
            "NOT_FOUND,404,false",
            "NOT_DUE,409,false",
            "UNAVAILABLE,503,false",
            "UNKNOWN,202,false"
    })
    void mapsCancelResultToHttpContract(OrderCancelResult result, int expectedStatus, boolean success) throws Exception {
        when(orders.cancel(1L, 80101L, OrderCancelReason.USER)).thenReturn(result);

        var response = mvc.perform(post("/orders/1/cancel"))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.success").value(success));
        if (success) {
            response.andExpect(jsonPath("$.data").value(result.name()));
        } else {
            response.andExpect(jsonPath("$.errorMsg").isNotEmpty());
        }
    }

    @Test
    void rejectsNonPositiveAndNonNumericOrderId() throws Exception {
        mvc.perform(post("/orders/0/pay")).andExpect(status().isBadRequest());
        mvc.perform(post("/orders/abc/cancel")).andExpect(status().isBadRequest());
        verifyNoInteractions(orders);
    }

    @Test
    void unimplementedTodoReturns503AndNeverSuccess() throws Exception {
        when(orders.pay(1L, 80101L)).thenThrow(new UnsupportedOperationException("TODO H1"));
        when(orders.cancel(1L, 80101L, OrderCancelReason.USER))
                .thenThrow(new UnsupportedOperationException("TODO H2"));

        mvc.perform(post("/orders/1/pay"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorMsg").value("订单生命周期功能暂不可用"));
        mvc.perform(post("/orders/1/cancel"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorMsg").value("订单生命周期功能暂不可用"));
    }
}
