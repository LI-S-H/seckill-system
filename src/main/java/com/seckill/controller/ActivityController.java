package com.seckill.controller;

import com.seckill.dto.request.CreateActivity;
import com.seckill.dto.request.CreateProduct;
import com.seckill.result.Result;
import com.seckill.service.ActivityService;
import com.seckill.service.SeckillService;
import com.seckill.utils.UserHolder;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class ActivityController {
    private final ActivityService service;
    private final SeckillService seckillService;

    /** 只接受路径中的活动编号，用户身份取自登录会话。受理后返回订单号和处理状态。 */
    @PostMapping("/activities/{id}/seckill")
    public Result seckill(@PathVariable @Positive long id) {
        return Result.ok(seckillService.reserve(id, UserHolder.getUser().getId()));
    }

    /** 创建商品并返回商品编号。 */
    @PostMapping("/admin/products")
    public Result createProduct(@Valid @RequestBody CreateProduct product) {
        return Result.ok(service.createProduct(product));
    }

    /** 每次提交都创建独立草稿，返回活动编号。 */
    @PostMapping("/admin/activities")
    public Result createActivity(@Valid @RequestBody CreateActivity activity) {
        return Result.ok(service.createDraft(activity));
    }

    /** 发布指定草稿，重复请求返回相同活动编号。 */
    @PostMapping("/admin/activities/{id}/publish")
    public Result publish(@PathVariable @Positive long id) {
        service.publish(id);
        return Result.ok(id);
    }

    /** 按活动编号读取已发布的活动。 */
    @GetMapping("/activities/{id}")
    public Result detail(@PathVariable @Positive long id) {
        return Result.ok(service.detail(id));
    }
}
