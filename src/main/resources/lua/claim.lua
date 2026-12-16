-- KEYS[1] 全局活动 ZSet，KEYS[2] 当前活动 pending ZSet。
-- ARGV[1] 活动 ID 字符串，ARGV[2] 再次领取间隔（毫秒），ARGV[3] 本批上限。

-- {-1} 表示参数错误，{-2} 表示键类型异常，空表仅表示没有可领取的任务。
-- 1. 校验参数和对应的键。三个 ARGV 都必须是正整数字符串，避免小数、负数、空白。
if #KEYS < 2 or #ARGV < 3
        or not string.match(ARGV[1], "^[1-9]%d*$")
        or not string.match(ARGV[2], "^[1-9]%d*$")
        or not string.match(ARGV[3], "^[1-9]%d*$") or tonumber(ARGV[3]) > 500 then
    return {-1}
end

local globalActivityType = redis.call("TYPE", KEYS[1]).ok
local currentActivityPendingType = redis.call("TYPE", KEYS[2]).ok
if (globalActivityType ~= "none" and globalActivityType ~= "zset") or
        (currentActivityPendingType ~= "none" and currentActivityPendingType ~= "zset") then
    return {-2}
end

-- 2. 读取活动结束时间；未登记的活动不再补投。
local endTime = redis.call("ZSCORE", KEYS[1], ARGV[1])
if not endTime then
    return {}
end

-- 3. 用 TIME 换算当前毫秒，领取和顺延必须基于同一时刻。
local timeArr = redis.call("TIME")
local now = tonumber(timeArr[1]) * 1000 + math.floor(tonumber(timeArr[2]) / 1000)
local delay = tonumber(ARGV[2])
local limit = tonumber(ARGV[3])
local retryAt = now + delay

-- 已结束且 ZCARD 为 0（键不存在时也为 0）才清理全局索引
if now >= tonumber(endTime) and redis.call("ZCARD", KEYS[2]) == 0 then
    redis.call("ZREM", KEYS[1], ARGV[1])
    return {}
end

-- 4. 已结束但仍有消息的活动继续领取。取 score <= now 的成员并就地顺延，不能先删除。
local members = redis.call("ZRANGEBYSCORE", KEYS[2], "-inf", now, "LIMIT", 0, limit)
if #members == 0 then
    return {}
end
-- ZADD 接受交替排列的分值和成员。单批最多展开 1000 个参数，成员始终保留原字符串。
local updates = {}
for i, member in ipairs(members) do
    updates[2 * i - 1] = retryAt
    updates[2 * i] = member
end
redis.call("ZADD", KEYS[2], unpack(updates))
table.insert(members, 1, now)
return members
