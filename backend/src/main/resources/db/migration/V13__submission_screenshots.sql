-- 已有文档记录不变，允许经过校验的截图进入解析队列。
ALTER TABLE submission
    DROP CHECK chk_submission_file_type,
    MODIFY file_type VARCHAR(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL
        COMMENT 'docx/pdf 文档或 png/jpg/jpeg 截图',
    ADD CONSTRAINT chk_submission_format CHECK (file_type IN ('docx','pdf','png','jpg','jpeg'));
