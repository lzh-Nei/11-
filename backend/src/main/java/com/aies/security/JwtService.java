package com.aies.security;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.common.RedisKeys;
import com.aies.mapper.RbacMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * Token 服务（03-04 §2.1 / 04-04 S-10）。
 *
 * <p>AT：JWT（HS512），claims 含 userId(sub) + role，2h；登出后按 jti 入 Redis 黑名单至自然过期。
 * RT：64位随机串（非JWT），存 {@code auth:rt:token:{token}} → userId（TTL 7d），
 * 并以 {@code auth:rt:user:{userId}} 集合作索引支持"改密作废全部RT"；旋转=验旧→发新→删旧。
 * 键名定义见 {@link RedisKeys}。</p>
 *
 * <p>权限码读取与缓存见 {@link PermissionCache}，本类只负责令牌签发/解析与RT生命周期。</p>
 */
@Service
@RequiredArgsConstructor
public class JwtService {
    private static final int MIN_SECRET_BYTES = 64;

    /** 主角色优先级（签发AT的role claim与登录响应共用） */
    private static final List<String> ROLE_PRIORITY = List.of("ADMIN", "TEACHER", "STUDENT");

    private final StringRedisTemplate redis;
    private final RbacMapper rbacMapper;

    @Value("${jwt.secret}")
    private String secret;

    @Value("${jwt.access-token-minutes:120}")
    private long accessTokenMinutes;

    @Value("${jwt.refresh-token-days:7}")
    private long refreshTokenDays;

    private SecretKey signKey;
    private final SecureRandom random = new SecureRandom();

    /** 启动即校验密钥（S-14：零明文入库，.env 注入；HS512 需 ≥64 字节） */
    @PostConstruct
    void init() {
        if (!StringUtils.hasText(secret) || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                    "JWT密钥缺失或不足64字节：请在 .env 配置 JWT_SECRET（HS512要求≥64字节）");
        }
        this.signKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 登录成功后的双 Token 对（role 随签发一并返回，避免刷新链路二次查库）
     *
     * @param userId 用户主键
     * @param role 角色代码
     * @param accessToken 访问令牌
     * @param refreshToken 刷新令牌
     */
    public record TokenPair(long userId, String role, String accessToken, String refreshToken) {
    }

    /** 签发 AT + RT（登录 / 刷新共用） */
    public TokenPair issueTokens(long userId, String role) {
        long now = System.currentTimeMillis();
        long expiresAt = now + accessTokenMinutes * 60_000L;
        String accessToken = Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("role", role)
                .id(UUID.randomUUID().toString())
                .issuedAt(new Date(now))
                .expiration(new Date(expiresAt))
                .signWith(signKey)
                .compact();

        String refreshToken = newRefreshToken(userId);
        return new TokenPair(userId, role, accessToken, refreshToken);
    }

    /**
     * 解析并校验 AT（签名+有效期），返回登录主体。
     *
     * @throws BusinessException 40101 签名不符 / 已过期 / 格式非法
     */
    public LoginPrincipal parseAccessToken(String token) {
        try {
            Claims claims = Jwts.parser().verifyWith(signKey).build()
                    .parseSignedClaims(token).getPayload();
            long userId = Long.parseLong(claims.getSubject());
            long expiresAt = claims.getExpiration().getTime();
            return new LoginPrincipal(userId, claims.getId(), token,
                    claims.get("role", String.class), expiresAt);
        } catch (JwtException | IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
    }

    /** AT 是否已在登出黑名单 */
    public boolean isAccessTokenBlacklisted(String jti) {
        return Boolean.TRUE.equals(redis.hasKey(RedisKeys.accessBlacklist(jti)));
    }

    /** 登出：AT 入黑名单，TTL = 剩余有效期（S-10） */
    public void blacklistAccessToken(String jti, long expiresAtEpochMillis) {
        long remainingSeconds = (expiresAtEpochMillis - System.currentTimeMillis()) / 1000;
        if (remainingSeconds > 0) {
            redis.opsForValue().set(RedisKeys.accessBlacklist(jti), "1",
                    Duration.ofSeconds(remainingSeconds));
        }
    }

    /**
     * RT 旋转（A-03）：验旧 → 发新 AT+新RT → 删旧RT（防重放）。
     *
     * @throws BusinessException 40101 RT无效/已过期/已使用
     */
    public TokenPair rotateRefreshToken(String oldRefreshToken) {
        String tokenKey = RedisKeys.refreshToken(oldRefreshToken);
        String userIdRaw = redis.opsForValue().get(tokenKey);
        if (!StringUtils.hasText(userIdRaw)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        long userId = Long.parseLong(userIdRaw);
        redis.delete(tokenKey);
        redis.opsForSet().remove(RedisKeys.refreshTokenIndex(userId), oldRefreshToken);

        return issueTokens(userId, primaryRole(userId));
    }

    /** 改密/重置成功 → 作废该用户全部 RT（S-10） */
    public void revokeAllRefreshTokens(long userId) {
        String userKey = RedisKeys.refreshTokenIndex(userId);
        var members = redis.opsForSet().members(userKey);
        if (members != null) {
            members.forEach(token -> redis.delete(RedisKeys.refreshToken(token)));
        }
        redis.delete(userKey);
    }

    /**
     * 禁用账号：写禁用标记并作废全部 RT。
     *
     * <p>标记 TTL 取 RT 有效期（≥ AT 有效期），保证已签发 AT 在自然过期前一律被过滤器拒绝；
     * 解禁时删除标记，旧 AT 在剩余有效期内恢复可用（会话延续，不重新签发）。</p>
     */
    public void markUserDisabled(long userId) {
        redis.opsForValue().set(RedisKeys.userDisabled(userId), "1", Duration.ofDays(refreshTokenDays));
        revokeAllRefreshTokens(userId);
    }

    /** 解禁账号：清除禁用标记（RT 不恢复，用户需重新登录） */
    public void clearUserDisabled(long userId) {
        redis.delete(RedisKeys.userDisabled(userId));
    }

    public boolean isUserDisabled(long userId) {
        return Boolean.TRUE.equals(redis.hasKey(RedisKeys.userDisabled(userId)));
    }

    /** 主角色：ADMIN &gt; TEACHER &gt; STUDENT（签发AT的role claim与登录响应共用） */
    public String primaryRole(long userId) {
        List<String> roles = rbacMapper.selectRoleCodes(userId);
        if (roles == null || roles.isEmpty()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        return roles.stream()
                .filter(ROLE_PRIORITY::contains)
                .findFirst()
                .orElse(roles.get(0));
    }

    private String newRefreshToken(long userId) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        redis.opsForValue().set(RedisKeys.refreshToken(token), String.valueOf(userId),
                Duration.ofDays(refreshTokenDays));
        String userKey = RedisKeys.refreshTokenIndex(userId);
        redis.opsForSet().add(userKey, token);
        redis.expire(userKey, Duration.ofDays(refreshTokenDays));
        return token;
    }
}
