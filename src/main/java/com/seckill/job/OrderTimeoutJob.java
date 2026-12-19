package com.seckill.job;

import com.seckill.config.OrderTimeoutConfig;
import com.seckill.entity.SeckillOrder;
import com.seckill.enums.OrderCancelReason;
import com.seckill.enums.OrderCancelResult;
import com.seckill.mapper.SeckillOrderMapper;
import com.seckill.service.SeckillOrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/** 待支付订单超时扫描兜底任务，仅负责分批调度并调用统一 TIMEOUT 取消入口。 */
@Slf4j
@Component
@Profile("cloud")
@EnableScheduling
@ConditionalOnProperty(prefix = "seckill.order.timeout-scan", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class OrderTimeoutJob {
    private final SeckillOrderMapper orderMapper;
    private final SeckillOrderService orderService;
    private final OrderTimeoutConfig.Settings settings;

    /** 定时扫描到期未支付订单，按批次调用统一 TIMEOUT 取消入口。 */
    @Scheduled(initialDelayString = "${seckill.order.timeout-scan.interval-ms}",
            fixedDelayString = "${seckill.order.timeout-scan.interval-ms}")
    public void run() {
        // 1. 本轮截止时间固定，保证同一轮内不会把刚到期订单反复纳入。
        LocalDateTime cutoff = orderMapper.databaseNow();
        LocalDateTime afterExpireTime = null;
        Long afterId = null;
        int scanned = 0;
        int cancelled = 0;
        int failed = 0;
        for (int batch = 1; batch <= settings.maxBatchesPerRun(); batch++) {
            List<SeckillOrder> batchOrders;
            try {
                batchOrders = orderMapper.findExpiredUnpaid(cutoff, afterExpireTime, afterId, settings.batchSize());
            } catch (RuntimeException e) {
                // 查询失败中止本轮，不推进游标，下轮从当前位置重扫。
                log.error("超时扫描第 {} 批查询失败，本轮中止，afterExpireTime={}，afterId={}",
                        batch, afterExpireTime, afterId, e);
                break;
            }
            if (batchOrders.isEmpty()) {
                break;
            }
            for (SeckillOrder order : batchOrders) {
                scanned++;
                try {
                    OrderCancelResult result = orderService.cancel(order.getId(), null, OrderCancelReason.TIMEOUT);
                    switch (result) {
                        case CANCELLED -> cancelled++;
                        case ALREADY_CANCELLED -> log.debug("超时任务扫描,订单 {} 此前已取消", order.getId());
                        case PAID, FAILED, NOT_FOUND, NOT_DUE ->
                                log.info("订单 {} 超时扫描结果 {}，无需取消", order.getId(), result);
                        // 半消息未发出或结果未知，不绕过取消编排，留待下轮继续收敛。
                        case UNAVAILABLE, UNKNOWN ->
                                log.warn("订单 {} 超时扫描结果 {}，留待下轮", order.getId(), result);
                    }
                } catch (RuntimeException e) {
                    // 单笔异常不阻断本批其他订单，失败项由下轮重扫兜底。
                    failed++;
                    log.error("订单 {} 超时取消异常，留待下轮", order.getId(), e);
                }
            }
            // 2. 用本批最后一条的 expire_time 与 id 推进游标，不使用 OFFSET。
            SeckillOrder last = batchOrders.getLast();
            afterExpireTime = last.getExpireTime();
            afterId = last.getId();
            log.info("超时扫描第 {} 批完成，本批 {} 笔，累计扫描 {} 笔，取消 {} 笔，异常 {} 笔",
                    batch, batchOrders.size(), scanned, cancelled, failed);
            if (batchOrders.size() < settings.batchSize()) {
                // 不足一批说明本轮已扫完。
                break;
            }
        }
        log.info("超时扫描结束，扫描 {} 笔，取消 {} 笔，异常 {} 笔，cutoff={}", scanned, cancelled, failed, cutoff);
    }
}
