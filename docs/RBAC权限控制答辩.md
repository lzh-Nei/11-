# RBAC 权限控制答辩

## 四项演示

1. 登录认证。展示 AuthService.doLogin 和 LoginResponse，说明登录与刷新均返回主角色和 permissions。前端仍通过 GET /api/auth/me 加载用户资料及最新权限。展示响应时遮住两种令牌。
2. 接口授权。展示 AdminController 中的 @PreAuthorize 和 JwtAuthenticationFilter。以 GET /api/admin/roles 为例，匿名请求应返回 401，已登录但缺少 role:manage 应返回 403，具备该权限应返回 200。
3. 角色维护。管理端进入“功能模块 → 角色权限”（/modules?group=access&child=roles）。新增 HELPER，修改名称，在权限矩阵勾选、保存、取消勾选后再次保存。新角色初始没有权限，编码固定。学生和教师可附加自定义角色。内置角色不能改名或删除，仍关联用户的角色不能删除。演示时优先使用下面的自动化测试，避免改动真实账号。
4. JWT。展示 JwtService.issueTokens 和 parseAccessToken。访问令牌包含身份及主角色，后端逐请求加载权限集。更新角色授权后清理相关用户缓存，事务提交后再次清理。前端已打开的菜单可通过重新加载个人信息刷新。

## 无业务写入的复验

在 backend 目录执行 mvn.cmd "-Dtest=RoleAccessTest,RoleTransactionTest,JwtServiceTest,AuthControllerTest,AdminServiceTest" test。

RoleAccessTest 使用内存五表、模拟 Redis 和审计服务，经过实际 Spring Security 过滤器及控制器。仅对测试数据授予管理权限，同一枚 JWT 依次得到 403、200、403。RoleTransactionTest 覆盖回滚和提交后缓存清理。

在 frontend 目录执行 node scripts/test-role-editor.mjs。该测试在无头 Chrome 中加载真实组件，以模拟接口验证新增、改名、授权、撤权和删除。浏览器路径可通过 CHROME_PATH 指定。

上述检查不代表当前 Docker 版本已更新。上线后仍需用指定的测试账号复核双实例访问、Redis 失效和用户界面。
