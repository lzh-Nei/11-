package com.aies.service;

import com.aies.common.RoleCodes;
import com.aies.common.BusinessException;
import com.aies.common.RoleCodes;
import com.aies.common.ErrorCode;
import com.aies.common.RoleCodes;
import com.aies.dto.admin.AdminDtos.AdminPermissionVO;
import com.aies.common.RoleCodes;
import com.aies.dto.admin.AdminDtos.AdminRoleVO;
import com.aies.common.RoleCodes;
import com.aies.entity.SysPermission;
import com.aies.common.RoleCodes;
import com.aies.entity.SysRole;
import com.aies.common.RoleCodes;
import com.aies.entity.SysRolePermission;
import com.aies.common.RoleCodes;
import com.aies.entity.SysUserRole;
import com.aies.common.RoleCodes;
import com.aies.mapper.SysPermissionMapper;
import com.aies.common.RoleCodes;
import com.aies.mapper.SysRoleMapper;
import com.aies.common.RoleCodes;
import com.aies.mapper.SysRolePermissionMapper;
import com.aies.common.RoleCodes;
import com.aies.mapper.SysUserRoleMapper;
import com.aies.common.RoleCodes;
import com.aies.security.LoginPrincipal;
import com.aies.common.RoleCodes;
import com.aies.security.PermissionCache;
import com.aies.common.RoleCodes;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.aies.common.RoleCodes;
import lombok.RequiredArgsConstructor;
import com.aies.common.RoleCodes;
import org.springframework.stereotype.Service;
import com.aies.common.RoleCodes;
import org.springframework.transaction.annotation.Transactional;
import com.aies.common.RoleCodes;
import org.springframework.util.StringUtils;

import com.aies.common.RoleCodes;
import java.util.ArrayList;
import com.aies.common.RoleCodes;
import java.util.HashMap;
import com.aies.common.RoleCodes;
import java.util.LinkedHashMap;
import com.aies.common.RoleCodes;
import java.util.List;
import com.aies.common.RoleCodes;
import java.util.Map;
import com.aies.common.RoleCodes;
import java.util.Set;
import com.aies.common.RoleCodes;
import java.util.stream.Collectors;

/**
 * M3 管理端角色权限模块（UC-31/32）：角色矩阵读取与维护。
 *
 * <p>ADMIN 内置角色权限只读（防锁死）；STUDENT/TEACHER 可调整。
 * 变更后通过 {@link PermissionCache} 删除该角色全部用户的 auth:perm 缓存，实现 UC-32 即时生效。</p>
 */
@Service
@RequiredArgsConstructor
public class AdminRbacService {


    private final SysRoleMapper roleMapper;
    private final SysPermissionMapper permissionMapper;
    private final SysRolePermissionMapper rolePermMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final PermissionCache permissionCache;
    private final AdminAuditService auditService;

    /** 角色列表（含权限矩阵与用户数）：三次批量查询后在内存装配，避免按角色逐条回表 */
    public List<AdminRoleVO> roles() {
        List<SysRole> roles = roleMapper.selectList(
                new LambdaQueryWrapper<SysRole>().orderByAsc(SysRole::getId));
        Map<Long, String> codeById = permCodeById();
        Map<Long, List<String>> permCodesByRole = new HashMap<>();
        for (SysRolePermission relation : rolePermMapper.selectList(null)) {
            String code = codeById.get(relation.getPermId());
            if (code != null) {
                permCodesByRole.computeIfAbsent(relation.getRoleId(), key -> new ArrayList<>()).add(code);
            }
        }
        Map<Long, Long> userCountByRole = new HashMap<>();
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
        return permissionMapper.selectList(new LambdaQueryWrapper<SysPermission>()
                        .orderByAsc(SysPermission::getModule).orderByAsc(SysPermission::getId))
                .stream()
                .map(p -> new AdminPermissionVO(p.getId(), p.getPermCode(), p.getPermName(), p.getModule()))
                .toList();
    }

    /** 更新角色权限矩阵（ADMIN 拒改；未知权限码→30000；变更后即时失效该角色用户权限缓存） */
    @Transactional
    public void updateRolePermissions(long roleId, List<String> permCodes, LoginPrincipal principal) {
        SysRole role = roleMapper.selectById(roleId);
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
