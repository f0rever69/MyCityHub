package com.hmdp.listener;

import com.alibaba.otter.canal.client.CanalConnector;
import com.alibaba.otter.canal.client.CanalConnectors;
import com.alibaba.otter.canal.protocol.CanalEntry;
import com.alibaba.otter.canal.protocol.Message;
import com.hmdp.entity.Shop;
import com.hmdp.service.IShopService;
import com.hmdp.utils.CacheClient;
import com.hmdp.utils.RedisConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 监听 tb_shop binlog，将店铺缓存刷新到数据库当前状态。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "canal.enabled", havingValue = "true")
public class ShopCacheCanalListener {

    @Value("${canal.host:127.0.0.1}")
    private String host;

    @Value("${canal.port:11111}")
    private int port;

    @Value("${canal.destination:example}")
    private String destination;

    @Value("${canal.username:canal}")
    private String username;

    @Value("${canal.password:canal}")
    private String password;

    @Value("${canal.filter:dingping\\.tb_shop}")
    private String filter;

    @Value("${canal.batch-size:100}")
    private int batchSize;

    @Value("${canal.timeout-ms:100}")
    private long timeoutMs;

    @Resource
    private IShopService shopService;

    @Resource
    private CacheClient cacheClient;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile CanalConnector connector;
    private Thread worker;

    @PostConstruct
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        worker = new Thread(this::run, "canal-shop-cache-sync");
        worker.setDaemon(true);
        worker.start();
        log.info("Canal 商铺缓存同步监听已启动，destination={}, filter={}", destination, filter);
    }

    @PreDestroy
    public void stop() {
        running.set(false);
        if (worker != null) {
            worker.interrupt();
        }
        CanalConnector current = connector;
        if (current != null) {
            try {
                current.disconnect();
            } catch (Exception e) {
                log.debug("关闭 Canal 连接异常", e);
            }
        }
        if (worker != null) {
            try {
                worker.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void run() {
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            CanalConnector current = null;
            try {
                current = CanalConnectors.newSingleConnector(
                        new InetSocketAddress(host, port),
                        destination,
                        username,
                        password
                );
                current.connect();
                current.subscribe(filter);
                connector = current;
                log.info("Canal 连接成功，host={}, port={}, destination={}", host, port, destination);
                while (running.get() && !Thread.currentThread().isInterrupted()) {
                    consume(current);
                }
            } catch (Exception e) {
                if (running.get()) {
                    log.warn("Canal 商铺缓存同步异常，将重连，message={}", e.getMessage(), e);
                    sleepBeforeReconnect();
                }
            } finally {
                connector = null;
                if (current != null) {
                    try {
                        current.disconnect();
                    } catch (Exception e) {
                        log.debug("Canal 断开连接异常", e);
                    }
                }
            }
        }
    }

    private void consume(CanalConnector current) throws Exception {
        Message message = current.getWithoutAck(batchSize, timeoutMs, TimeUnit.MILLISECONDS);
        long batchId = message.getId();
        if (batchId == -1 || message.getEntries().isEmpty()) {
            return;
        }
        try {
            for (CanalEntry.Entry entry : message.getEntries()) {
                if (entry.getEntryType() != CanalEntry.EntryType.ROWDATA) {
                    continue;
                }
                String tableName = entry.getHeader().getTableName();
                if (!"tb_shop".equalsIgnoreCase(tableName)) {
                    continue;
                }
                CanalEntry.RowChange rowChange = CanalEntry.RowChange.parseFrom(entry.getStoreValue());
                if (!rowChange.getIsDdl()) {
                    handleRowChange(rowChange);
                }
            }
            current.ack(batchId);
        } catch (Exception e) {
            current.rollback(batchId);
            throw e;
        }
    }

    void handleRowChange(CanalEntry.RowChange rowChange) {
        CanalEntry.EventType eventType = rowChange.getEventType();
        if (eventType != CanalEntry.EventType.INSERT
                && eventType != CanalEntry.EventType.UPDATE
                && eventType != CanalEntry.EventType.DELETE) {
            return;
        }
        for (CanalEntry.RowData rowData : rowChange.getRowDatasList()) {
            Long beforeId = findId(rowData.getBeforeColumnsList());
            Long afterId = findId(rowData.getAfterColumnsList());
            if (eventType == CanalEntry.EventType.UPDATE
                    && beforeId != null
                    && !beforeId.equals(afterId)) {
                refreshShop(beforeId);
            }
            Long currentId = afterId != null ? afterId : beforeId;
            if (currentId != null) {
                refreshShop(currentId);
            }
        }
    }

    void refreshShop(Long shopId) {
        if (shopId == null) {
            return;
        }
        try {
            Shop latest = shopService.getById(shopId);
            String cacheKey = RedisConstants.CACHE_SHOP_KEY + shopId;
            if (latest == null) {
                cacheClient.setNull(cacheKey);
                log.info("Canal 同步删除后的空值缓存，shopId={}", shopId);
            } else {
                cacheClient.setWithLogicalExpire(
                        cacheKey,
                        latest,
                        RedisConstants.CACHE_SHOP_TTL,
                        TimeUnit.MINUTES
                );
                log.info("Canal 已刷新商铺逻辑过期缓存，shopId={}", shopId);
            }
        } catch (Exception e) {
            throw new IllegalStateException("刷新商铺缓存失败，shopId=" + shopId, e);
        }
    }

    private Long findId(List<CanalEntry.Column> columns) {
        for (CanalEntry.Column column : columns) {
            if ("id".equalsIgnoreCase(column.getName())) {
                if (column.getIsNull()) {
                    return null;
                }
                return Long.valueOf(column.getValue());
            }
        }
        return null;
    }

    private void sleepBeforeReconnect() {
        try {
            Thread.sleep(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
