package com.seckill.service;

import com.seckill.enums.SeckillResultCode;
import com.seckill.mq.message.OrderCreateMessage;
import com.seckill.mq.producer.OrderCreateProducer;
import com.seckill.redis.RedisIdWorker;
import com.seckill.redis.OrderReservationRedis;
import org.springframework.beans.factory.ObjectProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class SeckillService {
    private final RedisIdWorker ids;
    private final OrderReservationRedis script;
    // 默认环境只测试预扣，cloud 环境才注册生产者。
    private final ObjectProvider<OrderCreateProducer> producers;

    /** orderId 保持十进制字符串。PROCESSING 只代表请求已受理，不能据此发起支付。 */
    public record Receipt(String orderId, String status) {
    }

    /**
     * 预扣指定场次的一件商品。
     * @param activityId 请求路径中的正整数活动编号
     * @param userId 登录拦截器恢复的用户编号
     * @return 新订单或已有订单的受理凭证
     */
    public Receipt reserve(long activityId, long userId) {
        long orderId = ids.nextId("order");
        List<?> result = script.execute(activityId, userId, orderId);
        if (result == null || result.isEmpty() || !(result.getFirst() instanceof Long code)
                || code < 0 || code > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "预扣状态码异常");
        }
        SeckillResultCode status = SeckillResultCode.fromCode(code.intValue());
        if (status == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "未知的预扣状态码");
        }
        return switch (status) {
            case CACHE_ERROR -> {
                log.error("秒杀预扣校验异常，activityId={}，请检查缓存和脚本参数", activityId);
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, status.getLabel());
            }
            case ACTIVITY_UNAVAILABLE, NOT_STARTED, ENDED, SOLD_OUT ->
                    throw new ResponseStatusException(HttpStatus.CONFLICT, status.getLabel());
            case SUCCESS, DUPLICATE -> {
                // 重复请求必须返回已受理的原订单号，不能使用新生成的候选编号。
                if (result.size() < 2 || !(result.get(1) instanceof String orderNo) || orderNo.isBlank()) {
                    throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "预扣结果缺少订单号");
                }
                // 使用校验后的原订单号、activityId、userId 构建 OrderCreateMessage。
                // DUPLICATE 直接返回原凭证，不能投递，也不能用本次生成的新编号替换原编号。
                if (status == SeckillResultCode.SUCCESS) {
                    producers.ifAvailable(producer -> producer.send(
                            new OrderCreateMessage(Long.parseLong(orderNo), activityId, userId)));
                }
                yield new Receipt(orderNo, "PROCESSING");
            }
        };
    }
}
