-- 输入：
--   KEYS[1] 活动 Hash，键名 seckill:activity:{activityId}
--   KEYS[2] 购买记录 Hash，键名 seckill:buyers:{activityId}，与 KEYS[1] 使用同一活动哈希标签
--   ARGV[1] 用户编号字符串（正整数）
--   ARGV[2] 原订单号字符串（正整数，禁止 tonumber 转成浮点数比较）
-- 输出（与 OrderReleaseRedis.Result 保持一致）：
--   1  原购买标记等于 ARGV[2]：删除该购买标记，并仅将活动 Hash stock 加一，不改变原过期时间；返回 1
--   0  购买标记存在但属于新订单：保留新标记，禁止增加库存，返回 0
--   -1 购买标记缺失：禁止盲目增加库存，返回 -1
--   -2 活动 Hash 不存在：不重建活动 Key，返回 -2
--   -3 参数、键类型或 stock 字段非法（非整数、负数、超过安全上界等）：不写入，返回 -3

-- 1. 参数必须是正整数字符串。订单号只做字符串比较，禁止 tonumber 转成浮点数。
if #KEYS < 2 or #ARGV < 2
        or not string.match(ARGV[1], "^[1-9]%d*$")
        or not string.match(ARGV[2], "^[1-9]%d*$")
        or #ARGV[1] > 19 or #ARGV[2] > 19 then
    return -3
end

-- 2. 活动必须是 Hash；活动不存在时不重建，购买记录 Hash 允许不存在。
local activityType = redis.call("TYPE", KEYS[1]).ok
if activityType == "none" then
    return -2
end
local buyersType = redis.call("TYPE", KEYS[2]).ok
if activityType ~= "hash" or (buyersType ~= "none" and buyersType ~= "hash") then
    return -3
end

-- 3. 库存字段必须在写入前通过整数与安全上界校验，加一后仍须落在 MySQL INT 范围内。
local stock = redis.call("HGET", KEYS[1], "stock")
if not stock or (stock ~= "0" and not string.match(stock, "^[1-9]%d*$"))
        or tonumber(stock) >= 2147483647 then
    return -3
end

-- 4. 购买标记缺失不能盲加库存；标记指向新订单时保留标记且禁止加库存。
local orderId = redis.call("HGET", KEYS[2], ARGV[1])
if not orderId then
    return -1
end
if orderId ~= ARGV[2] then
    return 0
end

-- 5. 删除标记成功才加库存。所有失败点都在写之前返回，重试不会重复加库存。
if redis.call("HDEL", KEYS[2], ARGV[1]) ~= 1 then
    return -1
end
redis.call("HINCRBY", KEYS[1], "stock", 1)
return 1
