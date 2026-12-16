package com.seckill.service;

import com.seckill.config.SeckillProperties;
import com.seckill.dto.ActivityDetail;
import com.seckill.dto.CreateActivity;
import com.seckill.dto.CreateProduct;
import com.seckill.entity.Product;
import com.seckill.entity.SeckillActivity;
import com.seckill.mapper.ActivityMapper;
import com.seckill.mapper.ProductMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.springframework.http.HttpStatus.*;

@Service
@RequiredArgsConstructor
public class ActivityService {
    private static final int DRAFT = 0;
    private static final int PUBLISHED = 1;
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>();

    static {
        PUBLISH.setLocation(new ClassPathResource("lua/publish.lua"));
        PUBLISH.setResultType(Long.class);
    }

    private final SeckillProperties properties;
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

    /** 只有草稿首次发布并提交成功后才能开放抢购。预热失败时保持关闭，禁止用可能滞后的数据库余量自动补写。 */
    @Transactional
    public void publish(long id) {
        ActivityDetail activity = find(id);
        boolean ended = !activity.getEndTime().isAfter(LocalDateTime.now(ZONE));
        if (activity.getStatus() == PUBLISHED) {
            if (!ended) {
                publishCache(activity, "activate");
            }
            return;
        }
        if (activity.getStatus() != DRAFT || ended) {
            throw new ResponseStatusException(CONFLICT, "已关闭或已结束的活动不能发布");
        }
        if (mapper.publishDraft(id) != 1) {
            publishCache(activity, "activate");
            return;
        }
        // 事务内只写临时键。若数据库回滚，抢购脚本无法读到它，临时键到期自动清理。
        publishCache(activity, "prepare");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                publishCache(activity, "activate");
            }
        });
    }

    /** 发布重试只允许切换已准备好的临时键，不能根据数据库重新预扣或恢复库存。 */
    private void publishCache(ActivityDetail activity, String phase) {
        long id = activity.getId();
        long begin = activity.getBeginTime().atZone(ZONE).toInstant().toEpochMilli();
        long end = activity.getEndTime().atZone(ZONE).toInstant().toEpochMilli();
        long expires = Math.addExact(end, properties.retention().toMillis());
        List<String> keys = List.of(SeckillProperties.activityKey(id), SeckillProperties.preparingKey(id),
                SeckillProperties.ACTIVITIES);
        Long ready = redis.execute(PUBLISH, keys, phase, Long.toString(begin), Long.toString(end),
                activity.getStock().toString(), Long.toString(expires), activity.getInitialStock().toString(),
                Long.toString(id));
        if (!Long.valueOf(1).equals(ready)) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "活动缓存未就绪，请核对库存");
        }
    }

    /** 已发布活动在结束前读取实时库存，结束后仍展示数据库余量，缓存保留供后续核对。 */
    public ActivityDetail detail(long id) {
        ActivityDetail activity = find(id);
        if (activity.getStatus() != PUBLISHED) {
            throw new ResponseStatusException(NOT_FOUND, "活动未发布");
        }
        activity.setPhase(activity.phaseAt(LocalDateTime.now(ZONE)));
        if (activity.getPhase() != ActivityDetail.Phase.ENDED) {
            activity.setStock(stock(id));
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

    /** 旧版 String 仅用于展示，不能用它重新初始化抢购库存。 */
    private int stock(long id) {
        String stock = redis.<String, String>opsForHash().get(SeckillProperties.activityKey(id), "stock");
        if (stock == null) {
            stock = redis.opsForValue().get("seckill:stock:{" + id + "}");
        }
        if (stock == null) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "活动库存暂不可用");
        }
        try {
            int remaining = Integer.parseInt(stock);
            if (remaining >= 0) {
                return remaining;
            }
        } catch (NumberFormatException ignored) {
            // 库存损坏属于服务异常，不能被全局参数校验误报成手机号错误。
        }
        throw new ResponseStatusException(SERVICE_UNAVAILABLE, "活动库存异常");
    }
}
