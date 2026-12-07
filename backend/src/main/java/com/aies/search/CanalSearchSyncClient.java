package com.aies.search;

import com.alibaba.otter.canal.client.CanalConnector;
import com.alibaba.otter.canal.client.impl.SimpleCanalConnector;
import com.alibaba.otter.canal.protocol.CanalEntry;
import com.alibaba.otter.canal.protocol.Message;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.util.List;

/**
 * Canal 增量同步客户端（search.canal.enabled=true 时装配）。
 *
 * <p>守护线程内 connect → subscribe → 循环拉取 binlog，ROWDATA 的 INSERT/UPDATE
 * 走 {@link SearchIndexSyncService#upsertById}（回查 DB 组装文档），DELETE 走
 * {@link SearchIndexSyncService#delete}。批次处理失败 rollback，连接异常断开后
 * sleep 5 秒重连；{@link PreDestroy} 中断开连接。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "search.canal", name = "enabled", havingValue = "true")
public class CanalSearchSyncClient {

    private static final int BATCH_SIZE = 100;
    private static final long RETRY_MILLIS = 5000L;

    private final SearchProperties properties;
    private final SearchIndexSyncService indexSyncService;

    private volatile boolean running = true;
    private volatile CanalConnector connector;
    private Thread worker;

    @PostConstruct
    public void start() {
        worker = new Thread(this::consumeLoop, "canal-search-sync");
        worker.setDaemon(true);
        worker.start();
    }

    @PreDestroy
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
        closeConnector();
    }

    private void consumeLoop() {
        SearchProperties.Canal config = properties.getCanal();
        while (running) {
            try {
                if (connector == null) {
                    connector = new SimpleCanalConnector(
                            new InetSocketAddress(config.getHost(), config.getPort()),
                            config.getUsername(), config.getPassword(), config.getDestination());
                    connector.connect();
                    connector.subscribe("ai_evaluate_qq\\..*");
                    log.info("Canal 检索同步已连接 {}:{} destination={}", config.getHost(),
                            config.getPort(), config.getDestination());
                }
                // getWithoutAck 保证异常时可以 rollback，避免批次静默丢失
                Message message = connector.getWithoutAck(BATCH_SIZE);
                long batchId = message.getId();
                if (batchId == -1 || message.getEntries().isEmpty()) {
                    continue;
                }
                try {
                    handleEntries(message.getEntries());
                    connector.ack(batchId);
                } catch (Exception ex) {
                    log.warn("Canal 批次处理失败，回滚 batchId={}: {}", batchId, ex.getMessage());
                    connector.rollback(batchId);
                }
            } catch (Exception ex) {
                log.warn("Canal 连接/消费异常，{}ms 后重连: {}", RETRY_MILLIS, ex.getMessage());
                closeConnector();
                sleepQuietly();
            }
        }
    }

    private void handleEntries(List<CanalEntry.Entry> entries) throws Exception {
        for (CanalEntry.Entry entry : entries) {
            if (entry.getEntryType() != CanalEntry.EntryType.ROWDATA) {
                continue;
            }
            String type = typeOf(entry.getHeader().getTableName());
            if (type == null) {
                continue;
            }
            CanalEntry.RowChange rowChange = CanalEntry.RowChange.parseFrom(entry.getStoreValue());
            CanalEntry.EventType eventType = rowChange.getEventType();
            if (eventType != CanalEntry.EventType.INSERT
                    && eventType != CanalEntry.EventType.UPDATE
                    && eventType != CanalEntry.EventType.DELETE) {
                continue;
            }
            for (CanalEntry.RowData row : rowChange.getRowDatasList()) {
                boolean deleted = eventType == CanalEntry.EventType.DELETE;
                Long id = idOf(deleted ? row.getBeforeColumnsList() : row.getAfterColumnsList());
                if (id == null) {
                    continue;
                }
                if (deleted) {
                    indexSyncService.delete(type + ":" + id);
                } else {
                    indexSyncService.upsertById(type, id);
                }
            }
        }
    }

    private static String typeOf(String tableName) {
        if (tableName == null) {
            return null;
        }
        return switch (tableName.toLowerCase(java.util.Locale.ROOT)) {
            case "task" -> "task";
            case "submission" -> "submission";
            case "evaluation_result" -> "evaluation";
            case "sys_user" -> "user";
            default -> null;
        };
    }

    private static Long idOf(List<CanalEntry.Column> columns) {
        for (CanalEntry.Column column : columns) {
            if ("id".equalsIgnoreCase(column.getName())) {
                try {
                    return Long.parseLong(column.getValue());
                } catch (NumberFormatException ex) {
                    return null;
                }
            }
        }
        return null;
    }

    private void closeConnector() {
        CanalConnector current = connector;
        connector = null;
        if (current != null) {
            try {
                current.disconnect();
            } catch (Exception ex) {
                log.debug("Canal 断开连接异常: {}", ex.getMessage());
            }
        }
    }

    private static void sleepQuietly() {
        try {
            Thread.sleep(RETRY_MILLIS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
