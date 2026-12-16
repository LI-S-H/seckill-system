-- KEYS: 正式活动键、临时键、全局活动 ZSet。ARGV: 阶段、开始、结束、库存、过期时间、库存上限、活动 ID。
local active, preparing = KEYS[1], KEYS[2]
local indexType = redis.call('TYPE', KEYS[3]).ok
if indexType ~= 'none' and indexType ~= 'zset' then
    return 0
end
if ARGV[1] == 'prepare' then
    if redis.call('EXISTS', active) == 1 then
        return 0
    end
    redis.call('HSET', preparing, 'beginTime', ARGV[2], 'endTime', ARGV[3], 'stock', ARGV[4])
    return redis.call('PEXPIREAT', preparing, ARGV[5])
end

-- 只有 MySQL 已提交才进入该分支。并发重试优先保留已开放场次的实时余量。
local source = active
if redis.call('EXISTS', active) == 0 then
    source = preparing
end

if redis.call('TYPE', source).ok ~= 'hash' then
    return 0
end

local fields = redis.call('HMGET', source, 'beginTime', 'endTime', 'stock')
if fields[1] ~= ARGV[2] or fields[2] ~= ARGV[3] or not fields[3]
    or not string.match(fields[3], '^%d+$') or tonumber(fields[3]) > tonumber(ARGV[6])
    or redis.call('PEXPIRETIME', source) <= tonumber(ARGV[3]) then
    return 0
end

-- 先登记再开放，避免登记失败时新活动已经可以抢购。重试可补回索引，不改库存。
-- 全局索引与活动键跨槽，此脚本依赖当前的单机 Redis。
redis.call('ZADD', KEYS[3], ARGV[3], ARGV[7])
if source == preparing then
    -- 重命名沿用绝对过期时间，成功后临时键消失。
    return redis.call('RENAMENX', preparing, active)
end
return 1
