package com.aies.model;

import lombok.Data;

/**
 * 审计概览投影：总量 / 今日新增 / 近24小时（一次聚合查询的结果行）。
 */
@Data
public class AuditCountRow {

    private long total;

    private long today;

    private long last24h;
}
