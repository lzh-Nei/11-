package com.aies.common;

/**
 * 权限点常量（S-06）：与 sys_permission 种子（V1__baseline.sql）一一对应，共26个。
 *
 * <p>角色-权限映射以 sys_role_permission 为唯一事实源（当前 ADMIN 23 / TEACHER 17 / STUDENT 9 行），
 * 代码侧不再维护角色权限集副本，避免与库内数据漂移。
 * 写接口一律 {@code @PreAuthorize("hasAuthority(...)")} 引用本类常量，禁止裸字符串。</p>
 */
public final class PermissionConstants {

    private PermissionConstants() {
    }

    /* ===== auth（1） ===== */
    public static final String AUTH_LOGOUT = "auth:logout";

    /* ===== user（3） ===== */
    public static final String USER_ME = "user:me";
    public static final String USER_MANAGE = "user:manage";

    /* ===== task（4） ===== */
    public static final String TASK_CREATE = "task:create";
    public static final String TASK_PUBLISH = "task:publish";
    public static final String TASK_EDIT = "task:edit";
    public static final String TASK_VIEW = "task:view";

    /* ===== submission（2） ===== */
    public static final String SUBMISSION_UPLOAD = "submission:upload";
    public static final String SUBMISSION_VIEW = "submission:view";

    /* ===== evaluation（4） ===== */
    public static final String EVALUATION_VIEW = "evaluation:view";
    public static final String EVALUATION_REVIEW = "evaluation:review";
    public static final String EVALUATION_RE_EVALUATE = "evaluation:re-evaluate";
    public static final String EVALUATION_HISTORY_VIEW = "evaluation:history:view";

    /** 报表域（UC-25，V14 种子；管理员全局聚合=M3+ 候选留痕） */
    public static final String REPORT_VIEW_TEACHER = "report:view:teacher";
    public static final String REPORT_VIEW_STUDENT = "report:view:student";
    public static final String REPORT_REFRESH = "report:refresh";

    /* ===== report（2） ===== */
    public static final String REPORT_VIEW = "report:view";
    public static final String REPORT_EXPORT = "report:export";

    /* ===== chat（1，V20/V21） ===== */
    /** 在线聊天（学生 ↔ 任课教师；管理员 ↔ 全部教师） */
    public static final String CHAT_USE = "chat:use";

    /* ===== system（6） ===== */
    public static final String ROLE_MANAGE = "role:manage";
    public static final String SYSTEM_CONFIG = "system:config";
    public static final String CLASS_MANAGE = "class:manage";
    public static final String AUDIT_VIEW = "audit:view";
    public static final String LLM_CONFIG = "llm:config";
    public static final String PROMPT_MANAGE = "prompt:manage";
    public static final String GOLDEN_MANAGE = "golden:manage";
}
