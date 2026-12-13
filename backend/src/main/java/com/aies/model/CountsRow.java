package com.aies.model;

import lombok.Data;

/**
 * 系统规模计数投影：账号/班级/任务/提交/评价（一条聚合SQL的结果行，供大屏与系统概况复用）。
 */
@Data
public class CountsRow {

    private long users;

    private long classes;

    private long tasks;

    private long submissions;

    private long evaluations;
}
