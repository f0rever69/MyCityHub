package com.hmdp.interceptor;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.StrUtil;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.User;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.UserHolder;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import java.util.Map;
import java.util.HashMap;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

public class RefreshTokenInterceptor implements HandlerInterceptor {

    private  StringRedisTemplate stringRedisTemplate;
    private final RedissonClient redissonClient;

    public RefreshTokenInterceptor(StringRedisTemplate stringRedisTemplate) {
        this(stringRedisTemplate, null);
    }

    public RefreshTokenInterceptor(
            StringRedisTemplate stringRedisTemplate,
            RedissonClient redissonClient
    ) {
        this.stringRedisTemplate=stringRedisTemplate;
        this.redissonClient=redissonClient;
    }


    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // 防止复用的容器线程残留上一个请求的用户信息
        UserHolder.removeUser();
        //1.获取请求头中的token
        String token = request.getHeader("authorization");
        //2.基于token获取redis中的用户
        if (StrUtil.isBlank(token)) {
            return true;
        }
        String userKey = RedisConstants.LOGIN_USER_KEY + token;
        Map<Object, Object> map;
        if (redissonClient == null) {
            map = stringRedisTemplate.opsForHash().entries(userKey);
        } else {
            RMap<String, String> session = redissonClient.getMap(userKey, StringCodec.INSTANCE);
            map = new HashMap<>(session.readAllMap());
            if (!map.isEmpty()) {
                session.expire(Duration.ofMinutes(30));
            }
        }
        //3.判断用户是否存在
        if(map.isEmpty()) {
            return true;
        }
        //5.将查询到Hash数据转换为userDTO对象
        UserDTO userDTO = BeanUtil.fillBeanWithMap(map, new UserDTO(), false);
        //6.存在，保存用户信息到ThreadLocal
        UserHolder.saveUser(userDTO);
        //7.刷新有效期
        if (redissonClient == null) {
            stringRedisTemplate.expire(userKey,30, TimeUnit.MINUTES);
        }
        //放行
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) throws Exception {
        UserHolder.removeUser();
    }
}
