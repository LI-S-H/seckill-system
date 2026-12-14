package com.seckill.service;

import com.seckill.dto.ActivityDetail;
import com.seckill.dto.CreateActivity;
import com.seckill.dto.CreateProduct;
import com.seckill.entity.Product;
import com.seckill.entity.SeckillActivity;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
public class ActivityService {
    private static final int DRAFT = 0;
    private static final int PUBLISHED = 1;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final ActivityMapper mapper;
    private final ProductMapper productMapper;
    private final StringRedisTemplate redis;

    /** 保存上架商品并返回数据库生成的编号。 */
    public long createProduct(CreateProduct product) {
        Product entity = new Product();
        entity.setName(product.name().strip());
        entity.setOriginalPrice(product.originalPrice());
        productMapper.insert(entity);
        return entity.getId();
    }

    /** 校验上架状态、价格、起止时间后创建草稿，内容相同的活动可独立编号。 */
    public long createDraft(CreateActivity activity) {
        Integer price = productMapper.activePrice(activity.productId());
        if (price == null) {
            throw new ResponseStatusException(NOT_FOUND, "商品不存在或已下架");
        }
        if (activity.seckillPrice() > price) {
            throw new ResponseStatusException(BAD_REQUEST, "秒杀价不能高于商品原价");
        }
        if (!activity.endTime().isAfter(activity.beginTime())
                || !activity.endTime().isAfter(LocalDateTime.now(ZONE))) {
            throw new ResponseStatusException(BAD_REQUEST, "结束时间必须晚于开始时间和当前时间");
        }
        SeckillActivity draft = new SeckillActivity();
        draft.setProductId(activity.productId());
        draft.setTitle(activity.title().strip());
        draft.setSeckillPrice(activity.seckillPrice());
        draft.setInitialStock(activity.stock());
        draft.setStock(activity.stock());
        draft.setBeginTime(activity.beginTime());
        draft.setEndTime(activity.endTime());
        draft.setStatus(DRAFT);
        mapper.insert(draft);
        return draft.getId();
    }

    /** 同一活动只允许首次发布初始化库存。Redis 异常时回滚数据库的发布状态。 */
    @Transactional
    public void publish(long id) {
        ActivityDetail activity = find(id);
        if (activity.getStatus() == PUBLISHED) {
            return;
        }
        Duration ttl = Duration.between(LocalDateTime.now(ZONE), activity.getEndTime());
        if (activity.getStatus() != DRAFT || ttl.toMillis() <= 0) {
            throw new ResponseStatusException(CONFLICT, "已关闭或已结束的活动不能发布");
        }
        if (mapper.publishDraft(id) == 1) {
            // Redis 写成功而数据库提交失败时，重试沿用首次写入值。
            redis.opsForValue().setIfAbsent(stockKey(id), activity.getStock().toString(), ttl);
        }
    }

    /** 只展示已发布活动。结束后库存键自然过期，展示数据库剩余库存。 */
    public ActivityDetail detail(long id) {
        ActivityDetail activity = find(id);
        if (activity.getStatus() != PUBLISHED) {
            throw new ResponseStatusException(NOT_FOUND, "活动未发布");
        }
        if (activity.getEndTime().isAfter(LocalDateTime.now(ZONE))) {
            String stock = redis.opsForValue().get(stockKey(id));
            if (stock == null) {
                throw new ResponseStatusException(SERVICE_UNAVAILABLE, "活动库存暂不可用");
            }
            activity.setStock(Integer.valueOf(stock));
        }
        return activity;
    }

    private ActivityDetail find(long id) {
        ActivityDetail activity = mapper.find(id);
        if (activity == null) {
            throw new ResponseStatusException(NOT_FOUND, "活动不存在或商品已下架");
        }
        return activity;
    }

    private String stockKey(long id) {
        return "seckill:stock:{" + id + "}";
    }
}
