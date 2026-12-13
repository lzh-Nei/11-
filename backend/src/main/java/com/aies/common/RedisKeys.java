package com.aies.common;

/**
 * Redis 键命名唯一事实源（03-04 §2.3）。
 *
 * <p>此前各服务各自持有 {@code "auth:..."} 字符串常量，同一命名空间散落 7 个类，
 * 改一名要同步多处且容易拼错；此处按业务域集中定义，调用方只描述"哪个对象的键"，
 * 不再关心前缀拼接。TTL 属于业务参数（受配置驱动），仍由各服务自行决定。</p>
 */
public final class RedisKeys {

    private RedisKeys() {
    }

    /* ==================== 认证：图形验证码 ==================== */

    /** 图形验证码答案（{@code auth:captcha:{captchaId}}，TTL=auth.captcha.expire-seconds） */
    public static String captcha(String captchaId) {
        return "auth:captcha:" + captchaId;
    }

    /** 图形码生成限流（{@code auth:limit:captcha:{ip}}） */
    public static String captchaLimit(String clientIp) {
        return "auth:limit:captcha:" + clientIp;
    }

    /* ==================== 认证：登录/注册限流与锁定 ==================== */

    /** 登录限流，账号密码与邮箱码两个入口共用（{@code auth:limit:login:{ip}}） */
    public static String loginLimit(String clientIp) {
        return "auth:limit:login:" + clientIp;
    }

    /** 登录失败计数（{@code auth:login:fail:{username}}，S-04） */
    public static String loginFail(String username) {
        return "auth:login:fail:" + username;
    }

    /** 账号锁定标记（{@code auth:login:lock:{username}}，S-04） */
    public static String loginLock(String username) {
        return "auth:login:lock:" + username;
    }

    /** 发送邮箱验证码限流（{@code auth:limit:emailcode:{ip}}） */
    public static String emailCodeLimit(String clientIp) {
        return "auth:limit:emailcode:" + clientIp;
    }

    /** 注册限流（{@code auth:limit:register:{ip}}） */
    public static String registerLimit(String clientIp) {
        return "auth:limit:register:" + clientIp;
    }

    /* ==================== 认证：邮箱验证码 ==================== */

    /** 验证码本体（{@code auth:emailcode:{username}:{scene}}，S-11 一次性） */
    public static String emailCode(String username, String sceneKey) {
        return "auth:emailcode:" + username + ":" + sceneKey;
    }

    /** 验证码错误次数（{@code auth:emailcode:attempts:{username}:{scene}}） */
    public static String emailCodeAttempts(String username, String sceneKey) {
        return "auth:emailcode:attempts:" + username + ":" + sceneKey;
    }

    /** 单邮箱发送冷却（{@code auth:email:send:{email}}，S-12） */
    public static String emailCooldown(String email) {
        return "auth:email:send:" + email;
    }

    /** 单邮箱每小时发送上限计数（{@code auth:email:hour:{email}}，S-12） */
    public static String emailHourly(String email) {
        return "auth:email:hour:" + email;
    }

    /* ==================== 令牌（JwtService） ==================== */

    /** RT → userId 映射（{@code auth:rt:token:{token}}，TTL=refresh-token-days） */
    public static String refreshToken(String token) {
        return "auth:rt:token:" + token;
    }

    /** userId → RT 集合索引，支持"改密作废全部RT"（{@code auth:rt:user:{userId}}） */
    public static String refreshTokenIndex(long userId) {
        return "auth:rt:user:" + userId;
    }

    /** 已登出 AT 的 jti 黑名单（{@code auth:at:bl:{jti}}，TTL=AT剩余有效期） */
    public static String accessBlacklist(String jti) {
        return "auth:at:bl:" + jti;
    }

    /** 禁用账号标记（{@code auth:user:disabled:{userId}}）：过滤器据此立即拒绝已签发 AT */
    public static String userDisabled(long userId) {
        return "auth:user:disabled:" + userId;
    }

    /* ==================== 权限缓存（PermissionCache） ==================== */

    /** 用户权限码集合（{@code auth:perm:{userId}}，TTL 30min 兜底） */
    public static String permissions(long userId) {
        return "auth:perm:" + userId;
    }

    /* ==================== 报表缓存（ReportQueryService） ==================== */

    /** 报表四图聚合缓存前缀，后接 {@code {scope}:{userId}} */
    public static final String REPORT_OVERVIEW = "report:overview:";

    /** 报表缓存键（{@code report:overview:{scope}:{userId}}） */
    public static String reportOverview(String scope, long userId) {
        return REPORT_OVERVIEW + scope + ":" + userId;
    }

    /* ==================== MQ 消费单飞锁（MqProcessingGuard） ==================== */

    /** 单飞锁（{@code aies:mq:lock:{key}}，随 TTL 自动释放） */
    public static String mqLock(String key) {
        return "aies:mq:lock:" + key;
    }

    /* ==================== 行为埋点（BehaviorEventService） ==================== */

    /** 埋点上报限流计数（{@code behavior:limit:{userId}}，TTL 60s） */
    public static String behaviorLimit(long userId) {
        return "behavior:limit:" + userId;
    }

    /* ==================== 规则推荐（RecommendService） ==================== */

    /** 单用户推荐缓存前缀，供提交/取消后整片失效（{@code rec:rules:{userId}:}） */
    public static String recommendUserPrefix(long userId) {
        return "rec:rules:" + userId + ":";
    }

    /** 推荐结果缓存（{@code rec:rules:{userId}:{scene}:{limit}[:{variant}]}） */
    public static String recommendCache(long userId, String scene, int limit, String variant) {
        String key = recommendUserPrefix(userId) + scene + ":" + limit;
        return variant == null || variant.isBlank() ? key : key + ":" + variant;
    }
}
