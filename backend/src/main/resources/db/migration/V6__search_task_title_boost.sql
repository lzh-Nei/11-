-- 任务标题权重索引
-- 依据《Web 全文检索》课件：title 命中应高于正文（fields boost = 2）。
-- MySQL 要求 MATCH 列与某个 FULLTEXT 索引列清单完全一致，故为 title 单建一条 ngram 索引，
-- 与 V5 的 (title, description) 复合索引并存：后者用于命中过滤，前者用于加权评分。
ALTER TABLE task ADD FULLTEXT INDEX ft_task_title (title) WITH PARSER ngram;
