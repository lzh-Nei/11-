-- 全文检索降级链路：MySQL 8 ngram FULLTEXT 索引（仅加索引，不改表结构）
-- search.es.enabled=false（默认）时由 MysqlSearchService 使用 MATCH ... AGAINST
-- 注：ngram 默认 token 长度 2，中文单字查询由应用层回退 LIKE
ALTER TABLE task ADD FULLTEXT INDEX ft_task_search (title, description) WITH PARSER ngram;
ALTER TABLE submission ADD FULLTEXT INDEX ft_submission_search (file_name) WITH PARSER ngram;
ALTER TABLE sys_user ADD FULLTEXT INDEX ft_user_search (username, real_name) WITH PARSER ngram;
ALTER TABLE evaluation_result ADD FULLTEXT INDEX ft_eval_search (ai_comment) WITH PARSER ngram;
