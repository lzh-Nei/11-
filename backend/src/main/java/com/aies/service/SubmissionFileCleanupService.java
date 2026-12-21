package com.aies.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

/** 打回事务内登记待清理对象，事务提交后可靠地重试删除。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubmissionFileCleanupService {
    private final JdbcTemplate jdbc;
    private final FileStorage storage;
    private final FileStoreService legacy;

    public void enqueue(String key, boolean cold) {
        if (key != null && !key.isBlank()) {
            storage.validateKey(key);
            jdbc.update("INSERT IGNORE INTO submission_file_cleanup(object_key,cold) VALUES (?,?)", key, cold);
        }
    }

    @Scheduled(fixedDelay = 5000, initialDelay = 5000)
    public void cleanupPending() {
        List<Cleanup> rows = jdbc.query("SELECT id,object_key,cold FROM submission_file_cleanup"
                        + " WHERE next_attempt_at<=NOW() ORDER BY id LIMIT 100",
                (rs, n) -> new Cleanup(rs.getLong(1), rs.getString(2), rs.getBoolean(3)));
        for (Cleanup row : rows) {
            try {
                clean(row);
                jdbc.update("DELETE FROM submission_file_cleanup WHERE id=?", row.id());
            } catch (Exception e) {
                jdbc.update("UPDATE submission_file_cleanup SET next_attempt_at=DATE_ADD(NOW(),INTERVAL 1 MINUTE)"
                        + " WHERE id=?", row.id());
                log.warn("打回文件清理待重试: id={} err={}", row.id(), e.getClass().getSimpleName());
            }
        }
    }

    private void clean(Cleanup row) throws Exception {
        if (row.cold()) {
            String traceId = row.key().substring("trace/".length(), row.key().length() - ".json".length());
            Integer refs = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM evaluation_result WHERE trace_id=?)"
                    + "+(SELECT COUNT(*) FROM evaluation_history WHERE trace_id=?)", Integer.class, traceId, traceId);
            if (refs != null && refs == 0) {
                storage.deleteCold(row.key());
            }
        } else {
            Integer refs = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM submission"
                    + " WHERE file_key=? OR parsed_text_key=?)"
                    + "+(SELECT COUNT(*) FROM golden_dataset WHERE sample_file_key=?)"
                    + "+(SELECT COUNT(*) FROM report_export_task WHERE file_key=?)",
                    Integer.class, row.key(), row.key(), row.key(), row.key());
            if (refs != null && refs == 0) {
                storage.deleteHot(row.key());
                legacy.deleteLegacySubmission(row.key());
            }
        }
    }

    private record Cleanup(long id, String key, boolean cold) {
    }
}
