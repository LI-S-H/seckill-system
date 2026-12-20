-- KEYS[1] 为登录会话，ARGV[1] 为续期毫秒数。只返回 UserDTO 所需字段。
local user = redis.call("HMGET", KEYS[1], "id", "nickName", "icon")
local id = user[1]
-- 用户编号按字符串校验，避免长整型精度丢失或给无效会话续期。
if not id or not string.match(id, "^[1-9]%d*$") or #id > 19
        or (#id == 19 and id > "9223372036854775807") then
    return {}
end
if redis.call("PEXPIRE", KEYS[1], ARGV[1]) ~= 1 then
    return {}
end
return user
