package com.hmdp.config;

import cn.hutool.core.util.StrUtil;
import com.hmdp.utils.RedisConstants;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.ClusterServersConfig;
import org.redisson.config.Config;
import org.redisson.config.SentinelServersConfig;
import org.redisson.config.SingleServerConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "redisson.enabled", havingValue = "true", matchIfMissing = true)
public class RedissonConfig {

    @Value("${redisson.address:redis://127.0.0.1:6379}")
    private String address;

    @Value("${redisson.mode:single}")
    private String mode;

    @Value("${redisson.sentinel-master:mymaster}")
    private String sentinelMaster;

    @Value("${redisson.sentinel-addresses:redis://127.0.0.1:26379,redis://127.0.0.1:26380,redis://127.0.0.1:26381}")
    private String sentinelAddresses;

    @Value("${redisson.cluster-addresses:redis://127.0.0.1:7000,redis://127.0.0.1:7001,redis://127.0.0.1:7002}")
    private String clusterAddresses;

    @Value("${redisson.password:}")
    private String password;

    @Value("${redisson.database:0}")
    private int database;

    @Value("${redisson.connection-minimum-idle-size:4}")
    private int connectionMinimumIdleSize;

    @Value("${redisson.connection-pool-size:16}")
    private int connectionPoolSize;

    @Bean(destroyMethod = "shutdown")
    public RedissonClient redissonClient(){
        Config config = new Config();
        int actualPoolSize = Math.max(1, connectionPoolSize);
        int actualMinIdle = Math.min(Math.max(0, connectionMinimumIdleSize), actualPoolSize);
        if ("cluster".equalsIgnoreCase(mode)) {
            String[] addresses = StrUtil.split(clusterAddresses, ',')
                    .toArray(new String[0]);
            ClusterServersConfig server = config.useClusterServers()
                    .addNodeAddress(addresses)
                    .setScanInterval(1000)
                    .setRetryAttempts(5)
                    .setRetryInterval(500)
                    .setMasterConnectionMinimumIdleSize(actualMinIdle)
                    .setMasterConnectionPoolSize(actualPoolSize)
                    .setSlaveConnectionMinimumIdleSize(actualMinIdle)
                    .setSlaveConnectionPoolSize(actualPoolSize);
            if (StrUtil.isNotBlank(password)) {
                server.setPassword(password);
            }
            return Redisson.create(config);
        }
        if ("sentinel".equalsIgnoreCase(mode)) {
            String[] addresses = StrUtil.split(sentinelAddresses, ',')
                    .toArray(new String[0]);
            SentinelServersConfig server = config.useSentinelServers()
                    .setMasterName(sentinelMaster)
                    .addSentinelAddress(addresses)
                    .setScanInterval(2000)
                    .setDatabase(database)
                    .setMasterConnectionMinimumIdleSize(actualMinIdle)
                    .setMasterConnectionPoolSize(actualPoolSize)
                    .setSlaveConnectionMinimumIdleSize(actualMinIdle)
                    .setSlaveConnectionPoolSize(actualPoolSize);
            if (StrUtil.isNotBlank(password)) {
                server.setPassword(password);
            }
            return Redisson.create(config);
        }
        SingleServerConfig server = config.useSingleServer()
                .setAddress(address)
                .setDatabase(database)
                .setConnectionMinimumIdleSize(actualMinIdle)
                .setConnectionPoolSize(actualPoolSize);
        if (StrUtil.isNotBlank(password)) {
            server.setPassword(password);
        }
        return Redisson.create(config);
    }
}
