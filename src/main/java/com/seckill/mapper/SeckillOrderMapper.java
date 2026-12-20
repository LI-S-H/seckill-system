package com.seckill.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.seckill.dto.internal.OrderTerms;
import com.seckill.entity.SeckillOrder;
import com.seckill.mq.message.OrderCreateMessage;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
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
    Optional<OrderCreateMessage> findIdentity(long orderId);

    /** 同场次非空消息共用商品、价格和数据库时间。返回插入行数，唯一冲突交给外层事务处理。 */
    @Insert("""
            <script>
            INSERT INTO tb_seckill_order
                (id, user_id, activity_id, product_id, amount, status, create_time, update_time, expire_time)
            VALUES
            <foreach collection="messages" item="m" separator=",">
                (#{m.orderId}, #{m.userId}, #{m.activityId}, #{terms.productId}, #{terms.seckillPrice},
                 1, #{terms.databaseTime}, #{terms.databaseTime}, #{expireTime})
            </foreach>
            </script>
            """)
    int insertOrders(@Param("messages") List<OrderCreateMessage> messages,
                     @Param("terms") OrderTerms terms, @Param("expireTime") LocalDateTime expireTime);

    /** 批量冲突回滚后按非空订单号集合核对三元组，缺失的订单仍需处理。 */
    @Select("""
            <script>
            SELECT id AS orderId, activity_id AS activityId, user_id AS userId FROM tb_seckill_order
            WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<OrderCreateMessage> findIdentities(@Param("ids") Set<Long> ids);

    /** 批量核对非空订单号集合，仅返回身份和状态。未落库的订单不出现在结果中。 */
    @Select("""
            <script>
            SELECT id, user_id, activity_id, status FROM tb_seckill_order
            WHERE id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<SeckillOrder> findForReconciliation(@Param("ids") Set<Long> ids);

    /**
     * 按三个条件更新为已支付（id、user_id、status=1 且 expire_time > 数据库当前时间），成功返回 1；
     * 调用方 SeckillOrderService.pay。
     */
    @Update("UPDATE tb_seckill_order " +
            "SET status = 2, pay_time = NOW() " +
            "WHERE id = #{orderId} AND user_id = #{userId} AND status = 1 AND expire_time > NOW()")
    int markPaid(@Param("orderId") long orderId, @Param("userId") long userId);

    /** 一轮扫描使用相同的数据库截止时间，避免应用主机时钟漂移。 */
    @Select("SELECT NOW()")
    LocalDateTime databaseNow();

    /** 同一条查询内读取订单身份、状态及数据库到期判断。 */
    record CancelState(long userId, long activityId, int status, boolean expired) {}

    @Select("SELECT user_id, activity_id, status, expire_time <= NOW() AS expired FROM tb_seckill_order WHERE id = #{id}")
    CancelState findCancelState(long id);

    /** 查询本人订单最新状态供支付 0 行分流，查不到返回空；调用方 SeckillOrderService.pay。 */
    @Select("SELECT id, status " +
            "FROM tb_seckill_order WHERE id = #{orderId} AND user_id = #{userId}")
    SeckillOrder findOwnedOrder(@Param("orderId") long orderId, @Param("userId") long userId);

    /**
     * 成功返回 1，不修改已支付/已取消/创建失败订单；调用方 OrderTransactionService.cancelOrder。
     */
    @Update("""
        <script>
            UPDATE tb_seckill_order
            SET status = 4, cancel_time = NOW()
            WHERE id = #{orderId} AND user_id = #{userId} AND activity_id = #{activityId} AND status = 1
            <if test="timeout">AND expire_time &lt;= NOW()</if>
        </script>
        """)
    int cancelUnpaid(@Param("orderId") long orderId, @Param("userId") long userId,
                     @Param("activityId") long activityId, @Param("timeout") boolean timeout);

    /**
     * 查询过期未支付订单，按 (expire_time, id) 游标升序扫描，limit <= 500；
     * 调用方 OrderTimeoutJob.run。
     */
    @Select("""
            <script>
                SELECT id, user_id, activity_id, product_id, amount, status, expire_time, pay_time, cancel_time, create_time, update_time
                FROM tb_seckill_order
                WHERE status = 1
                   AND expire_time &lt;= #{cutoff}
                  <if test="afterExpireTime != null and afterId != null">
                      AND (expire_time &gt; #{afterExpireTime}
                           OR (expire_time = #{afterExpireTime} AND id &gt; #{afterId}))
                  </if>
                ORDER BY expire_time, id
                LIMIT #{limit}
            </script>
            """)
    List<SeckillOrder> findExpiredUnpaid(@Param("cutoff") LocalDateTime cutoff,
                                         @Param("afterExpireTime") LocalDateTime afterExpireTime,
                                         @Param("afterId") Long afterId,
                                         @Param("limit") int limit);
}
