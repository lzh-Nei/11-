package com.aies.service;

import com.aies.entity.SysRole;
import com.aies.entity.User;
import com.aies.mapper.RbacMapper;
import com.aies.mapper.SysRoleMapper;
import com.aies.mapper.SysUserRoleMapper;
import com.aies.mapper.UserMapper;
import com.aies.security.LoginPrincipal;
import com.aies.security.PermissionCache;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** 使用独占内存库和真实角色关联 Mapper，验证事务代理而非手动回滚。 */
class RoleTransactionTest {
    private final SingleConnectionDataSource db =
            new SingleConnectionDataSource("jdbc:h2:mem:;MODE=MySQL", "sa", "", true);
    private final JdbcTemplate jdbc = new JdbcTemplate(db);
    private final LoginPrincipal admin = new LoginPrincipal(1L, "test", "", "ADMIN", 0L);
    private AdminUserService service;
    private PermissionCache cache;

    @org.junit.jupiter.api.AfterEach
    void close() {
        db.destroy();
    }

    @BeforeEach
    void setup() throws Exception {
        jdbc.execute("CREATE TABLE sys_role(id BIGINT PRIMARY KEY, role_code VARCHAR(32) UNIQUE)");
        jdbc.execute("CREATE TABLE sys_user_role(user_id BIGINT, role_id BIGINT REFERENCES sys_role(id),"
                + " PRIMARY KEY(user_id,role_id))");
        jdbc.update("INSERT INTO sys_role VALUES (1,'STUDENT'),(2,'TEACHER')");
        jdbc.update("INSERT INTO sys_user_role VALUES (3,1)");
        MybatisConfiguration config = new MybatisConfiguration();
        config.addMapper(RbacMapper.class);
        config.addMapper(SysUserRoleMapper.class);
        MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
        factory.setConfiguration(config);
        factory.setDataSource(db);
        SqlSessionTemplate sql = new SqlSessionTemplate(factory.getObject());
        UserMapper users = mock(UserMapper.class);
        User user = new User();
        user.setId(3L);
        when(users.selectById(3L)).thenReturn(user);
        SysRoleMapper roles = mock(SysRoleMapper.class);
        when(roles.selectList(any())).thenReturn(List.of(role("TEACHER"), role("REMOVED")));
        cache = mock(PermissionCache.class);
        AdminUserService target = new AdminUserService(users, roles, sql.getMapper(SysUserRoleMapper.class),
                null, sql.getMapper(RbacMapper.class), null, cache, mock(AdminAuditService.class),
                null, null, null, null, null, null, null);
        ProxyFactory proxy = new ProxyFactory(target);
        TransactionInterceptor tx = new TransactionInterceptor();
        tx.setTransactionManager(new DataSourceTransactionManager(db));
        tx.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        proxy.addAdvice(tx);
        service = (AdminUserService) proxy.getProxy();
    }

    private SysRole role(String code) {
        SysRole role = new SysRole();
        role.setRoleCode(code);
        return role;
    }

    private List<Long> roleIds() {
        return jdbc.queryForList("SELECT role_id FROM sys_user_role WHERE user_id=3", Long.class);
    }

    @Test
    void secondCacheEvictionOnlyRunsOnCommit() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        PermissionCache realCache = new PermissionCache(mock(RbacMapper.class), redis);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        String key = com.aies.common.RedisKeys.permissions(3L);
        tx.executeWithoutResult(status -> {
            realCache.evict(3L);
            status.setRollbackOnly();
        });
        verify(redis, times(1)).delete(key);
        tx.executeWithoutResult(status -> realCache.evict(3L));
        verify(redis, times(3)).delete(key);
    }

    @Test
    void successfulChangeCommits() {
        service.updateRoles(3L, List.of("TEACHER"), admin);
        assertThat(roleIds()).containsExactly(2L);
    }

    @Test
    void missingSecondRoleRollsBackFirstInsertAndDelete() {
        assertThatThrownBy(() -> service.updateRoles(3L, List.of("TEACHER", "REMOVED"), admin))
                .hasMessageContaining("角色已变更");
        assertThat(roleIds()).containsExactly(1L);
    }

    @Test
    void checkedFailureAfterWriteAlsoRollsBack() {
        doAnswer(call -> {
            assertThat(roleIds()).containsExactly(2L);
            throw new java.io.IOException("checked test failure");
        }).when(cache).evict(3L);
        assertThatThrownBy(() -> service.updateRoles(3L, List.of("TEACHER"), admin))
                .hasRootCauseInstanceOf(java.io.IOException.class);
        assertThat(roleIds()).containsExactly(1L);
    }

    @Test
    void failureAfterWriteRestoresOldRole() {
        doAnswer(call -> {
            assertThat(roleIds()).containsExactly(2L);
            throw new IllegalStateException("cache unavailable");
        }).when(cache).evict(3L);
        assertThatThrownBy(() -> service.updateRoles(3L, List.of("TEACHER"), admin))
                .isInstanceOf(IllegalStateException.class).hasMessage("cache unavailable");
        assertThat(roleIds()).containsExactly(1L);
    }
}
