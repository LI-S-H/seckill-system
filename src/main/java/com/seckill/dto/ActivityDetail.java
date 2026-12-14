package com.seckill.dto;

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
}
