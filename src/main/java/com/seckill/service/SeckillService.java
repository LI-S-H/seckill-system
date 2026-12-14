package com.seckill.service;

import com.seckill.enums.SeckillResultCode;
import com.seckill.utils.RedisIdWorker;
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
    private final ReservationScript script;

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
                yield new Receipt(orderNo, "PROCESSING");
            }
        };
    }
}
