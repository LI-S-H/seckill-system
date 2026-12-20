-- KEYS 依次为活动 Hash、购买记录 Hash、待投递 ZSet、跨活动共享的 UTC 当日订单序列。
-- ARGV 依次为用户 ID、首次重试延迟毫秒数、序列键对应的 UTC 天数、订单纪元秒。

-- 将 2^32 拆成 4294 * 10^6 + 967296。各段均小于 2^53，完整订单号只以字符串传递。
local function orderId(seconds, sequence)
    local low = seconds * 967296 + sequence
    local high = seconds * 4294 + math.floor(low / 1000000)
    if high == 0 then
        return tostring(low)
    end
    return string.format("%.0f%06d", high, low % 1000000)
end

local epoch = tonumber(ARGV[4])
local day = tonumber(ARGV[3])
if #KEYS ~= 4 or #ARGV ~= 4 or ARGV[1] == "" or not epoch or not day
        or not string.match(ARGV[2], "^[1-9]%d*$") or #ARGV[2] > 16 then
    return {6}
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
-- 日序列与活动校验共用 Redis 时间。跨日时先通知 Java 换键，不能扣库存或消耗序列。
local unixSeconds = tonumber(timeArr[1])
local redisDay = math.floor(unixSeconds / 86400)
if day ~= redisDay then
    return {7, redisDay}
end
local seconds = unixSeconds - epoch
if seconds < 0 or seconds > 2147483647 then
    return {6}
end

-- 先拒绝损坏或已耗尽的序列，避免溢出到时间位。脚本内检查和递增之间不会插入其他请求。
local current = redis.pcall("GET", KEYS[4])
if current and (type(current) ~= "string" or not string.match(current, "^%d+$")
        or (#current > 1 and string.sub(current, 1, 1) == "0") or tonumber(current) >= 4294967295) then
    return {6}
end
local id = orderId(seconds, redis.call("INCR", KEYS[4]))
local retryAt = now + tonumber(ARGV[2])
local member = ARGV[1] .. ":" .. id

-- 5. 首次创建购买记录时同步活动的绝对过期时间，待投递记录独立保留。
redis.call("HINCRBY", KEYS[1], "stock", -1)
redis.call("HSET", KEYS[2], ARGV[1], id)
if orderType == "none" then
    redis.call("PEXPIREAT", KEYS[2], expireAt)
end
redis.call("ZADD", KEYS[3], retryAt, member)
return {0, id}