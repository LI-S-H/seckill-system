package com.seckill.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 正式订单使用抢购入口生成的订单号，金额单位为分。 */
@Data
@TableName("tb_seckill_order")
public class SeckillOrder {
    @TableId(type = IdType.INPUT)
    private Long id;
    private Long userId;
    private Long activityId;
    private Long productId;
    private Integer amount;
    private Integer status;
    private LocalDateTime expireTime;
    private LocalDateTime payTime;
    private LocalDateTime cancelTime;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
