package com.seckill.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.seckill.dto.internal.OrderTerms;
import com.seckill.dto.response.ActivityDetail;
import com.seckill.entity.SeckillActivity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface ActivityMapper extends BaseMapper<SeckillActivity> {
    /**
     * 根据活动编号读取活动详情。
     * @param id
     * @return 活动详情
     */
    @Select("""
            SELECT a.id, a.product_id, p.name AS product_name, a.title, p.original_price,
                   a.seckill_price, a.initial_stock, a.stock, a.begin_time, a.end_time, a.status
            FROM tb_seckill_activity a JOIN tb_product p ON p.id = a.product_id
            WHERE a.id = #{id} AND p.status = 1
            """)
    ActivityDetail find(long id);

    /** 只有首个将草稿更新为已发布的请求可初始化库存。 */
    @Update("UPDATE tb_seckill_activity SET status = 1 WHERE id = #{id} AND status = 0")
    int publishDraft(long id);

    /** 根据活动编号读取商品和价格。已受理的消息不以消费时的余量判断抢购资格。 */
    @Select("SELECT product_id, seckill_price, NOW() AS databaseTime FROM tb_seckill_activity WHERE id = #{id}")
    OrderTerms findOrderTerms(long id);

    /** 扣减库存。 */
    @Update("UPDATE tb_seckill_activity SET stock = stock - 1 WHERE id = #{id} AND stock > 0")
    int deductStock(long activityId);

    /** 同一场次合并扣减，只有数量为正且库存充足才返回 1。 */
    @Update("UPDATE tb_seckill_activity SET stock = stock - #{count} "
            + "WHERE id = #{id} AND #{count} > 0 AND stock >= #{count}")
    int deductBatch(@Param("id") long activityId, @Param("count") int count);

    /** 恢复库存。 */
    @Update("UPDATE tb_seckill_activity SET stock = stock + 1 WHERE id = #{activityId} AND stock < initial_stock")
    int restoreStock(@Param("activityId") long activityId);
}
