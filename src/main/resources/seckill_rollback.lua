local voucherId=ARGV[1]
local userId=ARGV[2]
local requestId=ARGV[3]

local stockKey=KEYS[1]
local orderKey=KEYS[2]
local requestKey=KEYS[3]

if(redis.call('sismember', orderKey, userId)==1) then
    redis.call('srem', orderKey, userId)
    redis.call('incrby', stockKey, 1)
    redis.call('del', requestKey)
end

return 0
