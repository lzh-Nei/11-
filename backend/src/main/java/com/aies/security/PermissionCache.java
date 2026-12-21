package com.aies.security;

import com.aies.common.RedisKeys;
import com.aies.mapper.RbacMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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
@Slf4j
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
        String key = RedisKeys.permissions(userId);
        invalidate(() -> redis.delete(key));
    }

    /** 批量失效（角色权限矩阵变更后按角色下所有用户失效） */
    public void evict(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        List<String> keys = userIds.stream().map(RedisKeys::permissions).toList();
        invalidate(() -> redis.delete(keys));
    }

    /** 保留原先的失败回滚语义；提交后再清理一次，缩短并发读取旧权限并回填的窗口。 */
    private void invalidate(Runnable remove) {
        remove.run();
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    remove.run();
                } catch (RuntimeException ex) {
                    log.warn("事务已提交，权限缓存二次清理失败，请核查 Redis", ex);
                }
            }
        });
    }
}
