-- 仅供 MySQL 已提交的 FAILED 订单使用。
-- KEYS[1] 活动 Hash，KEYS[2] 购买标记 Hash，KEYS[3] 异常 ZSet。
-- ARGV[1] 用户 ID，ARGV[2] 原订单 ID，ARGV[3] 本次扫描得到的 failed 分值（毫秒）。

-- 1. 校验参数。订单号保持原始字符串，分值必须是正整数字符串。
if #KEYS < 3 or #ARGV < 3
        or not string.match(ARGV[1], "^[1-9]%d*$")
        or not string.match(ARGV[2], "^[1-9]%d*$")
        or not string.match(ARGV[3], "^[1-9]%d*$") then
    return -1
end

-- 2. 校验键类型。缓存缺失或类型不符时不重建，保留 failed 供人工核对。
local activityType = redis.call("TYPE", KEYS[1]).ok
local buyersType = redis.call("TYPE", KEYS[2]).ok
local failedType = redis.call("TYPE", KEYS[3]).ok
if activityType ~= "hash" or (buyersType ~= "none" and buyersType ~= "hash")
        or (failedType ~= "none" and failedType ~= "zset") then
    return -1
end

-- 3. 核对分值。成员已被清理或被下一轮重新加入时都不能重复补偿。
local member = ARGV[1] .. ":" .. ARGV[2]
local score = redis.call("ZSCORE", KEYS[3], member)
if not score or tonumber(score) ~= tonumber(ARGV[3]) then
    return 0
end

-- 4. 校验库存字段与购买标记。标记必须指向同一订单，否则不能加库存。
local stock = redis.call("HGET", KEYS[1], "stock")
if not stock or (stock ~= "0" and not string.match(stock, "^[1-9]%d*$"))
        or tonumber(stock) >= 2147483647 then
    return -1
end

local orderId = redis.call("HGET", KEYS[2], ARGV[1])
if not orderId or orderId ~= ARGV[2] then
    return -1
end


-- 5. 删除标记成功才加库存，重试不会重复加；最后移除异常成员。
if redis.call("HDEL", KEYS[2], ARGV[1]) ~= 1 then
    return -1
end
redis.call("HINCRBY", KEYS[1], "stock", 1)
redis.call("ZREM", KEYS[3], member)
return 1

