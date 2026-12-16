-- KEYS[1] pending ZSet，KEYS[2] 异常 ZSet。
-- ARGV[1] 原始成员，ARGV[2] 本轮领取后分值，ARGV[3] 本轮领取时间（毫秒）。
-- -1 参数错误，-2 键类型异常，0 正常跳过，1 已转移。
-- 1. 校验参数。成员必须保持 userId:orderId 原始字符串，两个分值必须是正整数字符串。
if #KEYS < 2 or #ARGV < 3
        or not string.match(ARGV[1], "^[1-9]%d*:[1-9]%d*$")
        or not string.match(ARGV[2], "^[1-9]%d*$")
        or not string.match(ARGV[3], "^[1-9]%d*$") then
    return -1
end

-- 2. 校验键类型。pending 不存在说明记录已被确认回调清除，直接返回 0。
local pendingType = redis.call("TYPE", KEYS[1]).ok
local failedType = redis.call("TYPE", KEYS[2]).ok
if (pendingType ~= "none" and pendingType ~= "zset")
        or (failedType ~= "none" and failedType ~= "zset") then
    return -2
end

if pendingType == "none" then
    return 0
end

-- 3. 用 ZSCORE 核对分值：成员已被成功回调移除或被下一轮领取时都不能重复转移。
local score = redis.call("ZSCORE", KEYS[1], ARGV[1])
if not score or tonumber(score) ~= tonumber(ARGV[2]) then
    return 0
end

-- 4. 先写异常集合再移除 pending，中途失败仍可由 pending 重试。
redis.call("ZADD", KEYS[2], ARGV[3], ARGV[1])
redis.call("ZREM", KEYS[1], ARGV[1])
return 1
