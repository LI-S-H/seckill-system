package com.seckill.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.seckill.dto.ActivityDetail;
import com.seckill.entity.SeckillActivity;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface ActivityMapper extends BaseMapper<SeckillActivity> {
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
}
