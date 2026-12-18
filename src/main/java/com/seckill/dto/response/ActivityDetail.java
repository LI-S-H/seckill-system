package com.seckill.dto.response;

import lombok.Data;

import java.time.LocalDateTime;

/** 活动及商品信息。价格单位分，stock 为展示时剩余件数，status 为发布状态。 */
@Data
public class ActivityDetail {
    private Long id;
    private Long productId;
    private String productName;
    private String title;
    private Integer originalPrice;
    private Integer seckillPrice;
    private Integer initialStock;
    private Integer stock;
    private LocalDateTime beginTime;
    private LocalDateTime endTime;
    private Integer status;
    /** 已发布活动在查询时的阶段，沿用抢购脚本的左闭右开时间区间。 */
    private Phase phase;

    public enum Phase {
        NOT_STARTED, RUNNING, ENDED
    }

    /** 根据传入的北京时间计算阶段，结束时刻起停止抢购。 */
    public Phase phaseAt(LocalDateTime now) {
        if (now.isBefore(beginTime)) {
            return Phase.NOT_STARTED;
        }
        return now.isBefore(endTime) ? Phase.RUNNING : Phase.ENDED;
    }
}
