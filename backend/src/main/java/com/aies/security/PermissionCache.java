package com.aies.security;

import com.aies.common.RedisKeys;
import com.aies.mapper.RbacMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collection;
import java.util.List;

/**
 * 用户权限集缓存（五表RBAC → Redis Set {@code auth:perm:{userId}}，TTL 30min）。
 *
 * <p>读侧由 {@link JwtAuthenticationFilter} 装载，写侧由 AdminUserService/AdminRbacService 在
 * 角色或权限变更后失效，保证 UC-32 即时生效；TTL 仅作兜底。空权限集不写缓存，避免脏空集合
 * 屏蔽后续授权。</p>
 */
@Component
@RequiredArgsConstructor
public class PermissionCache {

    private static final Duration TTL = Duration.ofMinutes(30);

    private final RbacMapper rbacMapper;
    private final StringRedisTemplate redis;

    /** 权限集：缓存命中直接返回，未命中回源五表RBAC并写缓存 */
    public List<String> load(long userId) {
        String cacheKey = RedisKeys.permissions(userId);
        var cached = redis.opsForSet().members(cacheKey);
        if (cached != null && !cached.isEmpty()) {
            return List.copyOf(cached);
        }
        List<String> loaded = rbacMapper.selectPermCodes(userId);
        if (loaded == null || loaded.isEmpty()) {
            return List.of();
        }
        redis.opsForSet().add(cacheKey, loaded.toArray(new String[0]));
        redis.expire(cacheKey, TTL);
        return loaded;
    }

    /** 失效单个用户的权限缓存（用户状态/角色/资料变更后调用） */
    public void evict(long userId) {
        redis.delete(RedisKeys.permissions(userId));
    }

    /** 批量失效（角色权限矩阵变更后按角色下所有用户失效） */
    public void evict(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        redis.delete(userIds.stream().map(RedisKeys::permissions).toList());
    }
}
