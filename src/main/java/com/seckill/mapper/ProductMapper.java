package com.seckill.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.seckill.entity.Product;
import org.apache.ibatis.annotations.Select;

public interface ProductMapper extends BaseMapper<Product> {
    /** 按商品编号查询上架商品原价（分），不存在或已下架时返回空。 */
    @Select("SELECT original_price FROM tb_product WHERE id = #{id} AND status = 1")
    Integer activePrice(long id);
}
