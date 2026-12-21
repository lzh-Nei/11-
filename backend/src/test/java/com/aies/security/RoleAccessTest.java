package com.aies.security;

import com.aies.config.SecurityConfig;
import com.aies.config.CorsConfig;
import com.aies.controller.AdminController;
import com.aies.exception.ApiExceptionHandler;
import com.aies.mapper.RbacMapper;
import com.aies.mapper.SysPermissionMapper;
import com.aies.mapper.SysRoleMapper;
import com.aies.mapper.SysRolePermissionMapper;
import com.aies.mapper.SysUserRoleMapper;
import com.aies.service.AdminAuditService;
import com.aies.service.AdminRbacService;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 走实际 JWT、过滤器、方法鉴权和五表 SQL。仅使用内存测试数据。 */
class RoleAccessTest {
    private static final String PATH = "/api/admin/roles";

    @Configuration
    @EnableWebMvc
    static class WebConfig {
        @Bean
        ObjectMapper mapper() {
            return new ObjectMapper();
        }

        @Bean
        AdminController controller(AdminRbacService roles) {
            return new AdminController(null, roles, null, null, null, null, null, null, null);
        }
    }

    @Test
    void permissionsFollowGrantsWithoutReissuingJwt() throws Exception {
        var db = new SingleConnectionDataSource("jdbc:h2:mem:;MODE=MySQL", "sa", "", true);
        try (var context = new AnnotationConfigWebApplicationContext()) {
            var sql = setup(db);
            var sets = new java.util.HashMap<String, java.util.Set<String>>();
            var redis = fakeRedis(sets);
            var mapper = sql.getMapper(RbacMapper.class);
            var jwt = testJwt(redis, mapper);
            var cache = new PermissionCache(mapper, redis);
            var roles = new AdminRbacService(sql.getMapper(SysRoleMapper.class),
                    sql.getMapper(SysPermissionMapper.class), sql.getMapper(SysRolePermissionMapper.class),
                    sql.getMapper(SysUserRoleMapper.class), cache, mock(AdminAuditService.class),
                    com.aies.service.CacheFixture.create());
            context.setServletContext(new MockServletContext());
            context.addBeanFactoryPostProcessor(factory -> {
                factory.registerSingleton("roles", roles);
                factory.registerSingleton("queries", com.aies.service.CacheFixture.create());
                factory.registerSingleton("jwtFilter", new JwtAuthenticationFilter(jwt, cache));
            });
            context.register(com.aies.controller.CacheStatsController.class);
            context.register(WebConfig.class, CorsConfig.class, SecurityConfig.class, ApiExceptionHandler.class);
            context.refresh();
            MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
                    .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
            String student = "Bearer " + jwt.issueTokens(3L, "STUDENT").accessToken();
            String teacher = "Bearer " + jwt.issueTokens(2L, "TEACHER").accessToken();
            String admin = "Bearer " + jwt.issueTokens(1L, "ADMIN").accessToken();
            verifyStatsAccess(mvc, student, admin);
            verifyRoleAccess(mvc, admin, student, teacher);
            var actor = jwt.parseAccessToken(admin.substring(7));
            mvc.perform(post(PATH).header("Authorization", admin).contentType("application/json")
                    .content("{\"roleName\":\"助教\",\"roleCode\":\"HELPER\"}")).andExpect(status().isOk());
            Long id = new JdbcTemplate(db).queryForObject(
                    "SELECT id FROM sys_role WHERE role_code='HELPER' AND built_in=0", Long.class);
            mvc.perform(put(PATH + "/" + id).header("Authorization", admin).contentType("application/json")
                    .content("{\"roleName\":\"助教组\"}")).andExpect(status().isOk());
            assertThat(sql.getMapper(SysRoleMapper.class).selectById(id).getRoleName()).isEqualTo("助教组");
            assertThat(mapper.insertUserRole(3L, "HELPER")).isEqualTo(1);
            assertThat(mapper.selectRoleCodes(3L)).containsExactly("STUDENT", "HELPER");
            assertThat(jwt.primaryRole(3L)).isEqualTo("STUDENT");
            mvc.perform(put(PATH + "/" + id + "/permissions").header("Authorization", admin)
                    .contentType("application/json").content("{\"permCodes\":[\"role:manage\"]}"))
                    .andExpect(status().isOk());
            mvc.perform(get(PATH).header("Authorization", student)).andExpect(status().isOk());
            assertThat(sets.get(com.aies.common.RedisKeys.permissions(3L))).contains("role:manage");
            roles.updateRolePermissions(id, List.of(), actor);
            mvc.perform(get(PATH).header("Authorization", student)).andExpect(status().isForbidden());
            new JdbcTemplate(db).update("DELETE FROM sys_user_role WHERE role_id=?", id);
            mvc.perform(delete(PATH + "/" + id).header("Authorization", admin)).andExpect(status().isOk());
            assertThat(sql.getMapper(SysRoleMapper.class).selectById(id)).isNull();
        } finally {
            db.destroy();
        }
    }

    private void verifyRoleAccess(MockMvc mvc, String admin, String student, String teacher) throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).header("Authorization", admin)).andExpect(status().isOk());
        mvc.perform(get(PATH).header("Authorization", student)).andExpect(status().isForbidden());
        mvc.perform(delete(PATH + "/2").header("Authorization", teacher)).andExpect(status().isForbidden());
        mvc.perform(post(PATH).header("Authorization", student).contentType("application/json")
                .content("{\"roleName\":\"Helper\",\"roleCode\":\"HELPER\"}")).andExpect(status().isForbidden());
        mvc.perform(put(PATH + "/2/permissions").header("Authorization", teacher).contentType("application/json")
                .content("{\"permCodes\":[]}")).andExpect(status().isForbidden());
    }

    private void verifyStatsAccess(MockMvc mvc, String student, String admin) throws Exception {
        String stats = "/api/admin/cache/stats";
        mvc.perform(get(stats)).andExpect(status().isUnauthorized());
        mvc.perform(get(stats).header("Authorization", student)).andExpect(status().isForbidden());
        mvc.perform(get(stats).header("Authorization", admin)).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.data.hitRate").value(0.0));
    }

    private JwtService testJwt(StringRedisTemplate redis, RbacMapper mapper) {
        var jwt = new JwtService(redis, mapper);
        ReflectionTestUtils.setField(jwt, "secret", java.util.UUID.randomUUID().toString().repeat(2));
        ReflectionTestUtils.setField(jwt, "accessTokenMinutes", 120L);
        ReflectionTestUtils.setField(jwt, "refreshTokenDays", 7L);
        jwt.init();
        return jwt;
    }

    private StringRedisTemplate fakeRedis(java.util.Map<String, java.util.Set<String>> sets) {
        var redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
        var ops = redis.opsForSet();
        org.mockito.Mockito.doAnswer(call -> sets.get(call.getArgument(0)))
                .when(ops).members(org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.doAnswer(call -> {
            String key = call.getArgument(0);
            String[] values = (String[]) call.getRawArguments()[1];
            sets.put(key, java.util.Set.of(values));
            return (long) values.length;
        }).when(ops).add(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(String[].class));
        org.mockito.Mockito.doAnswer(call -> {
            java.util.Collection<String> keys = call.getArgument(0);
            keys.forEach(sets::remove);
            return (long) keys.size();
        }).when(redis).delete(org.mockito.ArgumentMatchers.<String>anyCollection());
        return redis;
    }

    private SqlSessionTemplate setup(SingleConnectionDataSource db) throws Exception {
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("CREATE TABLE sys_role(id BIGINT AUTO_INCREMENT PRIMARY KEY, role_code VARCHAR(20) UNIQUE,"
                + " role_name VARCHAR(32), built_in INT, create_time TIMESTAMP)");
        jdbc.execute("CREATE TABLE sys_user_role(id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT,"
                + " role_id BIGINT REFERENCES sys_role(id))");
        jdbc.execute("CREATE TABLE sys_permission(id BIGINT PRIMARY KEY, perm_code VARCHAR(64),"
                + " perm_name VARCHAR(32), module VARCHAR(32), create_time TIMESTAMP)");
        jdbc.execute("CREATE TABLE sys_role_permission(id BIGINT AUTO_INCREMENT PRIMARY KEY,"
                + " role_id BIGINT REFERENCES sys_role(id), perm_id BIGINT REFERENCES sys_permission(id))");
        jdbc.update("INSERT INTO sys_role(role_code,built_in) VALUES ('ADMIN',1),('TEACHER',1),('STUDENT',1)");
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES (1,1),(2,2),(3,3)");
        jdbc.update("INSERT INTO sys_permission(id,perm_code) VALUES (1,'role:manage'),(2,'system:config')");
        jdbc.update("INSERT INTO sys_role_permission(role_id,perm_id) VALUES (1,1),(1,2)");
        var config = new MybatisConfiguration();
        config.addMapper(RbacMapper.class);
        config.addMapper(SysRoleMapper.class);
        config.addMapper(SysUserRoleMapper.class);
        config.addMapper(SysPermissionMapper.class);
        config.addMapper(SysRolePermissionMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(db);
        factory.setConfiguration(config);
        return new SqlSessionTemplate(factory.getObject());
    }
}
