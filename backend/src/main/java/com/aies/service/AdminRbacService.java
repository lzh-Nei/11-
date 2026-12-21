package com.aies.service;

import com.aies.common.RoleCodes;
import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.dto.admin.AdminDtos.AdminPermissionVO;
import com.aies.dto.admin.AdminDtos.AdminRoleVO;
import com.aies.entity.SysPermission;
import com.aies.entity.SysRole;
import com.aies.entity.SysRolePermission;
import com.aies.entity.SysUserRole;
import com.aies.mapper.SysPermissionMapper;
import com.aies.mapper.SysRoleMapper;
import com.aies.mapper.SysRolePermissionMapper;
import com.aies.mapper.SysUserRoleMapper;
import com.aies.security.LoginPrincipal;
import com.aies.security.PermissionCache;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * M3 管理端角色权限模块（UC-31/32）：角色矩阵读取与维护。
 *
 * <p>ADMIN 内置角色权限只读（防锁死）；STUDENT/TEACHER 可调整。
 * 变更后通过 {@link PermissionCache} 删除该角色全部用户的 auth:perm 缓存，实现 UC-32 即时生效。</p>
 */
@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class AdminRbacService {


    private final SysRoleMapper roleMapper;
    private final SysPermissionMapper permissionMapper;
    private final SysRolePermissionMapper rolePermMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final PermissionCache permissionCache;
    private final AdminAuditService auditService;
    private final QueryCacheService cache;
    private static final String ROLE_CATALOG = "aies:catalog:roles";

    /** 仅预热显示字典。授权决策仍由 PermissionCache 和实际关联查询完成。 */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void warmup() {
        try {
            roleCatalog();
            permissions();
        } catch (RuntimeException ex) {
            log.warn("角色或权限目录预热失败，首次读取时重试", ex);
        }
    }

    private List<SysRole> roleCatalog() {
        return cache.read(ROLE_CATALOG, new com.fasterxml.jackson.core.type.TypeReference<List<SysRole>>() { },
                () -> roleMapper.selectList(new LambdaQueryWrapper<SysRole>().orderByAsc(SysRole::getId)),
                List::isEmpty, () -> 300L).value();
    }

    /** 角色列表（含权限矩阵与用户数）：三次批量查询后在内存装配，避免按角色逐条回表 */
    public List<AdminRoleVO> roles() {
        List<SysRole> roles = roleCatalog();
        Map<Long, String> codeById = permCodeById();
        Map<Long, List<String>> permCodesByRole = new HashMap<>(roles.size());
        for (SysRolePermission relation : rolePermMapper.selectList(null)) {
            String code = codeById.get(relation.getPermId());
            if (code != null) {
                permCodesByRole.computeIfAbsent(relation.getRoleId(), key -> new ArrayList<>()).add(code);
            }
        }
        Map<Long, Long> userCountByRole = new HashMap<>(roles.size());
        for (SysUserRole relation : userRoleMapper.selectList(null)) {
            userCountByRole.merge(relation.getRoleId(), 1L, Long::sum);
        }
        return roles.stream()
                .map(role -> new AdminRoleVO(role.getId(), role.getRoleCode(), role.getRoleName(),
                        role.getBuiltIn(), userCountByRole.getOrDefault(role.getId(), 0L),
                        permCodesByRole.getOrDefault(role.getId(), List.of()).stream().sorted().toList()))
                .toList();
    }

    /** 全量权限点（按模块排序，前端矩阵左列） */
    public List<AdminPermissionVO> permissions() {
        return cache.read("aies:catalog:permissions",
                new com.fasterxml.jackson.core.type.TypeReference<List<AdminPermissionVO>>() { },
                this::loadPermissions, List::isEmpty, () -> 600L).value();
    }

    private List<AdminPermissionVO> loadPermissions() {
        return permissionMapper.selectList(new LambdaQueryWrapper<SysPermission>()
                        .orderByAsc(SysPermission::getModule).orderByAsc(SysPermission::getId))
                .stream()
                .map(p -> new AdminPermissionVO(p.getId(), p.getPermCode(), p.getPermName(), p.getModule()))
                .toList();
    }

    /** 更新角色权限矩阵（ADMIN 拒改；未知权限码→30000；变更后即时失效该角色用户权限缓存） */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog("UPDATE_ROLE_PERMISSIONS")
    public void updateRolePermissions(long roleId, List<String> permCodes, LoginPrincipal principal) {
        SysRole role = roleMapper.lockRole(roleId);
        if (role == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "角色不存在");
        }
        if (RoleCodes.ADMIN.equals(role.getRoleCode())) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "内置管理员角色权限受保护（防锁死）");
        }
        List<String> codes = permCodes.stream().filter(StringUtils::hasText)
                .map(String::trim).distinct().toList();
        List<SysPermission> permissions = codes.isEmpty() ? List.of()
                : permissionMapper.selectList(new LambdaQueryWrapper<SysPermission>()
                        .in(SysPermission::getPermCode, codes));
        Set<String> found = permissions.stream().map(SysPermission::getPermCode).collect(Collectors.toSet());
        List<String> missing = codes.stream().filter(code -> !found.contains(code)).toList();
        if (!missing.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR,
                    "权限点不存在：" + String.join(",", missing));
        }
        Map<Long, String> codeById = permCodeById();
        List<String> before = permIdsOf(roleId).stream()
                .map(codeById::get)
                .filter(java.util.Objects::nonNull)
                .sorted().toList();

        rolePermMapper.delete(new LambdaQueryWrapper<SysRolePermission>()
                .eq(SysRolePermission::getRoleId, roleId));
        for (SysPermission permission : permissions) {
            SysRolePermission relation = new SysRolePermission();
            relation.setRoleId(roleId);
            relation.setPermId(permission.getId());
            rolePermMapper.insert(relation);
        }
        permissionCache.evict(userIdsOf(roleId));

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("roleCode", role.getRoleCode());
        detail.put("before", before);
        detail.put("after", codes.stream().sorted().toList());
        auditService.record(principal, "system", "UPDATE_ROLE_PERMISSIONS",
                "role:" + role.getRoleCode(), detail);
    }

    /** 新角色默认没有权限，编码创建后固定。 */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog("CREATE_ROLE")
    public Long createRole(String code, String name, LoginPrincipal principal) {
        SysRole role = new SysRole();
        role.setRoleCode(code);
        role.setRoleName(name.strip());
        role.setBuiltIn(0);
        try {
            roleMapper.insert(role);
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "角色编码已存在");
        }
        cache.invalidate(ROLE_CATALOG, false);
        auditService.record(principal, "system", "CREATE_ROLE", "role:" + code, Map.of("name", role.getRoleName()));
        return role.getId();
    }

    /** 修改自定义角色显示名称。 */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog("RENAME_ROLE")
    public void renameRole(long id, String name, LoginPrincipal principal) {
        SysRole role = customRole(id);
        String before = role.getRoleName();
        role.setRoleName(name.strip());
        roleMapper.updateById(role);
        cache.invalidate(ROLE_CATALOG, false);
        auditService.record(principal, "system", "RENAME_ROLE", "role:" + role.getRoleCode(),
                Map.of("before", before, "after", role.getRoleName()));
    }

    /** 仅删除未分配的自定义角色和对应授权。 */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog("DELETE_ROLE")
    public void deleteRole(long id, LoginPrincipal principal) {
        SysRole role = customRole(id);
        if (userRoleMapper.selectCount(new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getRoleId, id)) > 0) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "请先解除用户与该角色的关联");
        }
        rolePermMapper.delete(new LambdaQueryWrapper<SysRolePermission>().eq(SysRolePermission::getRoleId, id));
        roleMapper.deleteById(id);
        cache.invalidate(ROLE_CATALOG, false);
        auditService.record(principal, "system", "DELETE_ROLE", "role:" + role.getRoleCode(),
                Map.of("name", role.getRoleName()));
    }

    private SysRole customRole(long id) {
        SysRole role = roleMapper.lockRole(id);
        if (role == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "角色不存在");
        }
        if (!Integer.valueOf(0).equals(role.getBuiltIn())
                || Set.of(RoleCodes.ADMIN, RoleCodes.TEACHER, RoleCodes.STUDENT).contains(role.getRoleCode())) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "内置角色不可修改名称或删除");
        }
        return role;
    }

    private Map<Long, String> permCodeById() {
        return permissionMapper.selectList(null).stream()
                .collect(Collectors.toMap(SysPermission::getId, SysPermission::getPermCode));
    }

    private List<Long> permIdsOf(long roleId) {
        return rolePermMapper.selectList(new LambdaQueryWrapper<SysRolePermission>()
                        .eq(SysRolePermission::getRoleId, roleId))
                .stream().map(SysRolePermission::getPermId).toList();
    }

    private List<Long> userIdsOf(long roleId) {
        return userRoleMapper.selectList(new LambdaQueryWrapper<SysUserRole>()
                        .eq(SysUserRole::getRoleId, roleId))
                .stream().map(SysUserRole::getUserId).toList();
    }
}
