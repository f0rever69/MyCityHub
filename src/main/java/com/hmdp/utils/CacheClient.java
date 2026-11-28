package com.hmdp.utils;

import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

@Slf4j
@Component
public class CacheClient {
    private final StringRedisTemplate stringRedisTemplate;

    @Autowired(required = false)
    private RedissonClient redissonClient;

    public CacheClient(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }


    public void set(String key, Object value, Long time, TimeUnit unit){
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value),time,unit);
    }

    public void setWithLogicalExpire(String key,Object value,Long time,TimeUnit unit){
        //设置逻辑过期
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(unit.toSeconds(time)));
        //写入redis
        stringRedisTemplate.opsForValue().set(key,JSONUtil.toJsonStr(redisData));
    }

    public void setNull(String key) {
        stringRedisTemplate.opsForValue()
                .set(key, "", RedisConstants.CACHE_NULL_TTL, TimeUnit.MINUTES);
    }

    public <R,ID> R queryWithPassThrough(
            String keyPrefix, ID id, Class<R> type, Function<ID,R> dbFallback,Long time,TimeUnit unit){
        String key=keyPrefix+id;
        //1.尝试从Redis查询商铺缓存
        String json = stringRedisTemplate.opsForValue().get(key);
        //2.判断缓存是否存在
        if(StrUtil.isNotBlank(json)) { //判断字符串既不为null，也不是空字符串(""),且也不是空白字符
            // 兼容切换前的逻辑过期缓存格式：回源后改写为普通 JSON，避免误解析 RedisData
            if (isLogicalExpirePayload(json)) {
                json = null;
            } else {
                //3.存在，返回商铺信息
                return JSONUtil.toBean(json, type);
            }
        }
        //判断是否为空值
        if(json!=null){
            return null;
        }
        //4.不存在，根据id查询数据库
        R r = dbFallback.apply(id);
        //5.判断数据库中是否存在
        if(r==null){
            //6.不存在，返回错误状态码
            stringRedisTemplate.opsForValue().set(key,"",RedisConstants.CACHE_NULL_TTL,TimeUnit.MINUTES);
            return null;
        }
        //7.存在，写入redis，返回商铺信息
       this.set(key,r,time,unit);

        return r;

    }

    private boolean isLogicalExpirePayload(String json) {
        try {
            JSONObject object = JSONUtil.parseObj(json);
            return object.get("data") != null && object.get("expireTime") != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static final ExecutorService CACHE_REBUILD_EXECUTOR= Executors.newFixedThreadPool(10);
    public <R,ID> R queryWithLogicalExpire(
            String keyPrefix,ID id,Class<R> type,Function<ID,R> dbFallback,Long time,TimeUnit unit){
        String key=keyPrefix+id;
        //1.尝试从Redis查询商铺缓存
        String json = stringRedisTemplate.opsForValue().get(key);
        //2.缓存为空：空字符串代表数据库确认不存在，直接返回，防止缓存穿透
        if(StrUtil.isBlank(json)) { //判断字符串既不为null，也不是空字符串(""),且也不是空白字符
            if (json != null) {
                return null;
            }
            //3.缓存未预热时同步回源，并写入逻辑过期缓存或空值标记
            return loadAndWriteLogicalCache(key, id, dbFallback, time, unit);
        }

        //4.兼容普通 JSON 缓存，首次访问时迁移为带逻辑过期时间的格式
        if (!isLogicalExpirePayload(json)) {
            return loadAndWriteLogicalCache(key, id, dbFallback, time, unit);
        }

        //5.存在，将json反序列化为对象
        RedisData redisData = JSONUtil.toBean(json, RedisData.class);
        R shop = JSONUtil.toBean((JSONObject) redisData.getData(),type);
        LocalDateTime expireTime = redisData.getExpireTime();
        //6.判断是否过期
        if(expireTime.isAfter(LocalDateTime.now())) {
            //6.1.未过期，直接返回店铺信息
            return shop;
        }
        //6.2.已过期，需要缓存重建
        //7.缓存重建
        //7.1.获取互斥锁
        String lockKey=RedisConstants.LOCK_SHOP_KEY+id;
        RLock redissonLock = redissonClient == null ? null : redissonClient.getLock(lockKey);
        boolean isLock = false;
        try {
            isLock = redissonLock == null
                    ? tryLock(lockKey)
                    : redissonLock.tryLock(0, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("获取商铺缓存重建锁被中断，shopId={}", id);
            return shop;
        }
        //7.2.判断是否获取锁成功
        if(isLock){
            //7.3.成功，开启独立线程实现缓存重建
            CACHE_REBUILD_EXECUTOR.submit(()->{
                try {
                    rebuildLogicalCache(key, id, dbFallback, time, unit);
                }finally {
                    //7.4.释放锁；Redisson 支持锁持有者校验和看门狗续期
                    if (redissonLock == null) {
                        unLock(lockKey);
                    } else if (redissonLock.isHeldByCurrentThread()) {
                        redissonLock.unlock();
                    }
                }
            });

        }

        //7.5.当前请求立即返回旧数据，避免等待数据库
        return shop;

    }

    private <R, ID> R loadAndWriteLogicalCache(
            String key,
            ID id,
            Function<ID, R> dbFallback,
            Long time,
            TimeUnit unit
    ) {
        R value = dbFallback.apply(id);
        if (value == null) {
            setNull(key);
            return null;
        }
        setWithLogicalExpire(key, value, time, unit);
        return value;
    }

    private <R, ID> void rebuildLogicalCache(
            String key,
            ID id,
            Function<ID, R> dbFallback,
            Long time,
            TimeUnit unit
    ) {
        R value = dbFallback.apply(id);
        if (value == null) {
            setNull(key);
            return;
        }
        setWithLogicalExpire(key, value, time, unit);
    }
    /**
     * 创建锁
     * @param key
     * @return
     */
    private boolean tryLock(String key){
        Boolean flag = stringRedisTemplate.opsForValue().setIfAbsent(key, "1", 10, TimeUnit.SECONDS);
        return BooleanUtil.isTrue(flag);
    }

    /**
     * 封闭锁
     * @param key
     */
    private void unLock(String key){
        stringRedisTemplate.delete(key);
    }
}
