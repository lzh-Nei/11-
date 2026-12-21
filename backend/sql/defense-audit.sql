-- MySQL 8. Read-only inventory and consistency checks. No stored procedure or DDL.
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;
SET SESSION group_concat_max_len=1048576;
SELECT COUNT(*) AS tables_total FROM information_schema.tables WHERE table_schema=DATABASE();
SELECT COUNT(*) AS fk_total FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE();
SELECT GROUP_CONCAT(CONCAT('SELECT ''',table_name,''' AS table_name, COUNT(*) AS row_count FROM `',table_name,'`') ORDER BY table_name SEPARATOR ' UNION ALL ')
INTO @inventory FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' AND table_name REGEXP '^[a-zA-Z0-9_]+$';
PREPARE inventory FROM @inventory;
EXECUTE inventory;
DEALLOCATE PREPARE inventory;

-- Recheck even rows imported with FOREIGN_KEY_CHECKS disabled. Composite keys use all columns.
SELECT GROUP_CONCAT(CONCAT('SELECT ''',child_table,'.',fk,''' AS relation_name, COUNT(*) AS violations FROM `',child_table,'` c WHERE ',present,' AND NOT EXISTS (SELECT 1 FROM `',parent_table,'` p WHERE ',join_keys,')') SEPARATOR ' UNION ALL ')
INTO @checks FROM (
 SELECT table_name child_table, constraint_name fk, referenced_table_name parent_table,
 GROUP_CONCAT(CONCAT('c.`',column_name,'` IS NOT NULL') ORDER BY ordinal_position SEPARATOR ' AND ') present,
 GROUP_CONCAT(CONCAT('p.`',referenced_column_name,'`=c.`',column_name,'`') ORDER BY ordinal_position SEPARATOR ' AND ') join_keys
 FROM information_schema.key_column_usage
 WHERE table_schema=DATABASE() AND referenced_table_schema=DATABASE()
 AND CONCAT(table_name,constraint_name,referenced_table_name,column_name,referenced_column_name) REGEXP '^[a-zA-Z0-9_]+$'
 GROUP BY table_name,constraint_name,referenced_table_name
) pairs;
SET @checks=CONCAT('SELECT COUNT(*) AS checked_keys, SUM(violations) AS broken_links FROM (',@checks,') checked');
PREPARE physical_links FROM @checks;
EXECUTE physical_links;
DEALLOCATE PREPARE physical_links;

SELECT 'chat_cursor_wrong_group_or_missing' AS rule_name, COUNT(*) AS violations
FROM chat_group_read r LEFT JOIN chat_group_message m ON m.id=r.last_read_id AND m.class_id=r.class_id
WHERE r.last_read_id<>0 AND m.id IS NULL
UNION ALL SELECT 'history_submission_mismatch',COUNT(*) FROM evaluation_history h JOIN evaluation_result e ON e.id=h.evaluation_id WHERE h.submission_id<>e.submission_id
UNION ALL SELECT 'appeal_submission_mismatch',COUNT(*) FROM evaluation_appeal a JOIN evaluation_result e ON e.id=a.evaluation_id WHERE a.submission_id<>e.submission_id
UNION ALL SELECT 'return_wrong_owner_or_task',COUNT(*) FROM submission_return_request r JOIN submission s ON s.id=r.submission_id WHERE s.student_id<>r.student_id OR s.task_id<>r.task_id
UNION ALL SELECT 'pending_return_missing_submission',COUNT(*) FROM submission_return_request r LEFT JOIN submission s ON s.id=r.submission_id WHERE r.status='PENDING' AND s.id IS NULL
UNION ALL SELECT 'duplicate_user_role',COUNT(*) FROM (SELECT user_id,role_id FROM sys_user_role GROUP BY user_id,role_id HAVING COUNT(*)>1) duplicates
UNION ALL SELECT 'duplicate_role_permission',COUNT(*) FROM (SELECT role_id,perm_id FROM sys_role_permission GROUP BY role_id,perm_id HAVING COUNT(*)>1) duplicates;
SELECT table_name AS missing_primary_key FROM information_schema.tables t WHERE t.table_schema=DATABASE() AND t.table_type='BASE TABLE' AND NOT EXISTS (SELECT 1 FROM information_schema.table_constraints k WHERE k.table_schema=t.table_schema AND k.table_name=t.table_name AND k.constraint_type='PRIMARY KEY');
SELECT table_name,index_columns,GROUP_CONCAT(index_name) AS identical_indexes FROM (
 SELECT table_name,index_name,non_unique,index_type,GROUP_CONCAT(CONCAT(column_name,':',IFNULL(sub_part,0),':',IFNULL(collation,'')) ORDER BY seq_in_index) index_columns
 FROM information_schema.statistics WHERE table_schema=DATABASE() GROUP BY table_name,index_name,non_unique,index_type
) indexes_by_columns GROUP BY table_name,non_unique,index_type,index_columns HAVING COUNT(*)>1;
ROLLBACK;
