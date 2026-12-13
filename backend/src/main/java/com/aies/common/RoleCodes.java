package com.aies.common;

/**
 * 角色编码常量（sys_role.role_code 与 JWT principal.role() 的唯一取值来源）。
 *
 * <p>业务侧只允许比较这里的常量，禁止在各 Service 重复声明私有字面量，
 * 避免新增角色时满仓库改字符串。</p>
 */
public final class RoleCodes {

    public static final String ADMIN = "ADMIN";
    public static final String TEACHER = "TEACHER";
    public static final String STUDENT = "STUDENT";

    private RoleCodes() {
    }
}
