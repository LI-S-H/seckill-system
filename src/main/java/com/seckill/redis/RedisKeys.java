package com.seckill.redis;

import java.time.LocalDate;

/** 统一管理 Redis 键名、锁键和扫描表达式。这里只负责生成字符串，Lua 参数顺序由各脚本封装类维护。 */
public final class RedisKeys {
    private RedisKeys() {
    }

    // 登录认证
    private static final String LOGIN_CODE_PREFIX = "seckill:code:";
    private static final String LOGIN_TOKEN_PREFIX = "seckill:token:";

    // 活动索引
    public static final String ACTIVITIES = "seckill:activities";

    // 分布式锁
    public static final String RECONCILIATION_LOCK = "seckill:lock:reconciliation";

    // 异常订单对账扫描
    public static final String FAILED_SCAN_PATTERN = "seckill:failed:*";
    public static final String FAILED_KEY_REGEX = "seckill:failed:\\{([1-9][0-9]*)}";

    /** 验证码键，手机号必须已通过接口校验。 */
    public static String loginCode(String phone) {
        return LOGIN_CODE_PREFIX + phone;
    }

    /** 登录会话键，令牌为一次性随机值。 */
    public static String loginToken(String token) {
        return LOGIN_TOKEN_PREFIX + token;
    }

    /** 活动 Hash 键，使用活动编号作为哈希标签。 */
    public static String activity(long activityId) {
        return "seckill:activity:{" + activityId + "}";
    }

    /** 发布事务内的临时活动键，抢购脚本不访问该键。 */
    public static String preparing(long activityId) {
        return "seckill:preparing:{" + activityId + "}";
    }

    /** 活动购买记录 Hash 键。 */
    public static String buyers(long activityId) {
        return "seckill:buyers:{" + activityId + "}";
    }

    /** 待投递订单 ZSet 键。 */
    public static String pending(long activityId) {
        return "seckill:pending:{" + activityId + "}";
    }

    /** 异常订单 ZSet 键，等待人工核对或自动补偿。 */
    public static String failed(long activityId) {
        return "seckill:failed:{" + activityId + "}";
    }

    /** 旧版展示兼容键，只能读取，不能用于初始化或恢复抢购库存。 */
    public static String legacyStock(long activityId) {
        return "seckill:stock:{" + activityId + "}";
    }

    /** 全局 ID 生成器键，按业务前缀和 UTC 日期隔离当日序号。 */
    public static String idGenerator(String keyPrefix, LocalDate utcDate) {
        return "seckill:icr:" + keyPrefix + ":" + utcDate;
    }
}
