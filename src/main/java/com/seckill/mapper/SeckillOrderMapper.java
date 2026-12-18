package com.seckill.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.seckill.mq.message.SeckillOrderMessage;
import com.seckill.entity.SeckillOrder;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface SeckillOrderMapper extends BaseMapper<SeckillOrder> {
    /**
     * 唯一键冲突后核对原订单。已取消的同一订单也不能因迟到消息再次扣库存。
     * @param orderId 消息携带的原订单号
     * @return 数据库中该订单的三个身份字段，查不到时返回空
     */
    @Select("SELECT id AS orderId, activity_id AS activityId, user_id AS userId FROM tb_seckill_order WHERE id = #{orderId}")
    Optional<SeckillOrderMessage> findIdentity(long orderId);

    /** 批量核对非空订单号集合，仅返回身份和状态。未落库的订单不出现在结果中。 */
    @Select("""
            <script>
            SELECT id, user_id, activity_id, status FROM tb_seckill_order
            WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<SeckillOrder> findForReconciliation(@Param("ids") Set<Long> ids);
}
