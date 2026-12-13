-- 全文检索改由 Elasticsearch 承担，移除 V5/V6 的 MySQL ngram 降级索引
-- （索引只影响 MATCH 查询规划，删除不改变表数据）
ALTER TABLE task DROP INDEX ft_task_search;
ALTER TABLE task DROP INDEX ft_task_title;
ALTER TABLE submission DROP INDEX ft_submission_search;
ALTER TABLE sys_user DROP INDEX ft_user_search;
ALTER TABLE evaluation_result DROP INDEX ft_eval_search;
