-- KEYS[1] 活动 Hash，KEYS[2] 购买记录 Hash，KEYS[3] 待投递 ZSet
-- ARGV[1] 用户 ID，ARGV[2] 候选订单 ID，ARGV[3] 首次重试延迟毫秒数
-- ID 始终按字符串处理，不能用 tonumber 转换长整型订单号。

-- 1. 写入前检查参数和键类型。Lua 运行时错误不会撤销已执行的写命令。
if #KEYS < 3 or #ARGV < 3 or ARGV[1] == "" or ARGV[2] == "" or not string.match(ARGV[3], "^[1-9]%d*$") or #ARGV[3] > 16 then
    return {6} -- 参数缺失或重试延迟不是数字
end
local activityType = redis.call("TYPE", KEYS[1]).ok
if activityType == "none" then
    return {1} -- 活动 Key 不存在，按第 1 步要求返回 {1}
end
local orderType = redis.call("TYPE", KEYS[2]).ok
local delayType = redis.call("TYPE", KEYS[3]).ok
if activityType ~= "hash" or (orderType ~= "none" and orderType ~= "hash") or (delayType ~= "none" and delayType ~= "zset") then
    return {6}
end

-- 2. 读取 beginTime、endTime、stock。活动不存在返回 {1}，字段损坏时按异常处理。
local fields = redis.call("HMGET", KEYS[1], "beginTime", "endTime", "stock")
local beginTime = tonumber(fields[1])
local endTime = tonumber(fields[2])
local stock = tonumber(fields[3])
-- HINCRBY 只接受规范的整数字符串，库存上限与数据库 INT 保持一致。
if not beginTime or not endTime or beginTime >= endTime or not stock
    or (fields[3] ~= "0" and not string.match(fields[3], "^[1-9]%d*$"))
    or stock > 2147483647 then
    return {6}
end
-- 用 Redis TIME 换算当前毫秒数。开始前返回 {2}，到达结束时间返回 {3}。
local timeArr = redis.call("TIME")
local now = tonumber(timeArr[1]) * 1000 + math.floor(tonumber(timeArr[2]) / 1000)

if now < beginTime then
    return {2}
end

if now >= endTime then
    return {3}
end

-- 3. 先查购买记录。已购买返回 {4, 原订单号}，再判断库存不足返回 {5}。
local orderNo = redis.call("HGET", KEYS[2], ARGV[1])
if orderNo then
    return {4, orderNo}
end
if stock == 0 then
    return {5}
end

-- 4. 所有可能失败的校验都在扣减前完成，购买标记必须覆盖整个活动。
local expireAt = redis.call("PEXPIRETIME", KEYS[1])
if expireAt <= endTime then
    return {6}
end
local retryAt = now + tonumber(ARGV[3])
local member = ARGV[1] .. ":" .. ARGV[2]

-- 5. 首次创建购买记录时同步活动的绝对过期时间，待投递记录独立保留。
redis.call("HINCRBY", KEYS[1], "stock", -1)
redis.call("HSET", KEYS[2], ARGV[1], ARGV[2])
if orderType == "none" then
    redis.call("PEXPIREAT", KEYS[2], expireAt)
end
redis.call("ZADD", KEYS[3], retryAt, member)
return {0, ARGV[2]}