-- 新增打回申请和持久化文件清理队列。既有提交不删除。
CREATE TABLE submission_return_request (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    task_id BIGINT NOT NULL,
    student_id BIGINT NOT NULL,
    submission_id BIGINT NOT NULL COMMENT '申请针对的旧提交ID；批准删除提交后仍用于审计',
    reason VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    decision_reason VARCHAR(500) NULL,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    decision_time DATETIME NULL,
    consumed_at DATETIME NULL,
    KEY idx_return_student_task (student_id, task_id, status, consumed_at),
    KEY idx_return_task (task_id, status),
    CONSTRAINT fk_return_task FOREIGN KEY (task_id) REFERENCES task(id) ON DELETE CASCADE,
    CONSTRAINT fk_return_student FOREIGN KEY (student_id) REFERENCES sys_user(id) ON DELETE CASCADE,
    CONSTRAINT chk_return_status CHECK (status IN ('PENDING','APPROVED','REJECTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE submission_file_cleanup (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    object_key VARCHAR(128) NOT NULL,
    cold TINYINT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_cleanup_object (object_key, cold)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
