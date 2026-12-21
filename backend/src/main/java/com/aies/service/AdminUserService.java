package com.aies.service;

import com.aies.common.RoleCodes;
import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.dto.admin.AdminDtos.AdminTeacherVO;
import com.aies.dto.admin.AdminDtos.AdminUserVO;
import com.aies.dto.admin.AdminDtos.CreateUserRequest;
import com.aies.dto.admin.AdminDtos.ResetPasswordResult;
import com.aies.dto.admin.AdminDtos.ResetUserPasswordRequest;
import com.aies.dto.admin.AdminDtos.UpdateUserRequest;
import com.aies.dto.admin.AdminDtos.UserDeletionImpactVO;
import com.aies.entity.AuditLog;
import com.aies.entity.EvaluationHistory;
import com.aies.entity.EvaluationResult;
import com.aies.entity.Submission;
import com.aies.entity.SysClass;
import com.aies.entity.SysRole;
import com.aies.entity.SysUserRole;
import com.aies.entity.Task;
import com.aies.entity.User;
import com.aies.mapper.AuditLogMapper;
import com.aies.mapper.EvaluationHistoryMapper;
import com.aies.mapper.EvaluationResultMapper;
import com.aies.mapper.RbacMapper;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.SysClassMapper;
import com.aies.mapper.SysRoleMapper;
import com.aies.mapper.SysUserRoleMapper;
import com.aies.mapper.TaskMapper;
import com.aies.mapper.UserMapper;
import com.aies.security.JwtService;
import com.aies.security.LoginPrincipal;
import com.aies.security.PermissionCache;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * M3 管理端用户模块（UC-06/07/09）：用户检索、禁用/启用、角色分配、教师下拉。
 *
 * <p>保护口径：不得修改当前登录账号；ADMIN 角色账号的角色/状态不可在此变更（防锁死）。
 * 禁用同时作废该用户全部 RT 并清理权限缓存；AT 按 S-10 同口径自然过期（最长2h）。</p>
 */
@Service
@RequiredArgsConstructor
public class AdminUserService {

    private static final String PASSWORD_REGEX = "^(?=.*[A-Za-z])(?=.*\\d).{8,32}$";
    private static final String EMAIL_REGEX = "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$";
    private static final String PHONE_REGEX = "^1[3-9]\\d{9}$";
    private static final String USERNAME_REGEX = "[A-Za-z0-9_]{4,20}";
    private static final int PHONE_PREFIX = 3;
    private static final int PHONE_SUFFIX = 4;
    private static final int TEMP_PASSWORD_LENGTH = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserMapper userMapper;
    private final SysRoleMapper roleMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final SysClassMapper classMapper;
    private final RbacMapper rbacMapper;
    private final JwtService jwtService;
    private final PermissionCache permissionCache;
    private final AdminAuditService auditService;
    private final AuditLogMapper auditLogMapper;
    private final TaskMapper taskMapper;
    private final SubmissionMapper submissionMapper;
    private final EvaluationHistoryMapper evaluationHistoryMapper;
    private final EvaluationResultMapper evaluationResultMapper;
    private final UserCascadeService userCascadeService;
    private final PasswordEncoder passwordEncoder;

    /** 用户分页：keyword 匹配账号/姓名，status 与 roleCode 可组合筛选 */
    public Page<AdminUserVO> list(long page, long size, String keyword,
                                  Integer status, String roleCode) {
        return list(page, size, keyword, status, roleCode, null, null);
    }

    /** 列表排序：sortBy 仅接受白名单字段，非法值退回默认（ID 倒序）。 */
    public Page<AdminUserVO> list(long page, long size, String keyword,
                                  Integer status, String roleCode,
                                  String sortBy, String sortOrder) {
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(User::getUsername, kw).or().like(User::getRealName, kw));
        }
        if (status != null) {
            wrapper.eq(User::getStatus, status);
        }
        if (StringUtils.hasText(roleCode)) {
            SysRole role = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                    .eq(SysRole::getRoleCode, roleCode.trim()));
            if (role == null) {
                return emptyPage(page, size);
            }
            List<Long> userIds = userRoleMapper.selectList(new LambdaQueryWrapper<SysUserRole>()
                            .eq(SysUserRole::getRoleId, role.getId()))
                    .stream().map(SysUserRole::getUserId).toList();
            if (userIds.isEmpty()) {
                return emptyPage(page, size);
            }
            wrapper.in(User::getId, userIds);
        }
        boolean asc = "asc".equalsIgnoreCase(sortOrder);
        switch (sortBy == null ? "" : sortBy) {
            case "username" -> wrapper.orderBy(true, asc, User::getUsername);
            case "realName" -> wrapper.orderBy(true, asc, User::getRealName);
            case "status" -> wrapper.orderBy(true, asc, User::getStatus);
            case "createTime" -> wrapper.orderBy(true, asc, User::getCreateTime);
            default -> wrapper.orderByDesc(User::getId);
        }

        Page<User> result = userMapper.selectPage(Page.of(page, size), wrapper);
        Map<Long, String> classNames = classNames(result.getRecords());
        Map<Long, List<String>> roleCodes = roleCodesByUser(result.getRecords());
        List<AdminUserVO> records = result.getRecords().stream()
                .map(user -> toVO(user, classNames, roleCodes.getOrDefault(user.getId(), List.of())))
                .toList();
        Page<AdminUserVO> voPage = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        voPage.setRecords(records);
        return voPage;
    }

    /** 启用/禁用（禁用→40103 登录拦截；RT 立即作废） */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(module = "user", value = "UPDATE_STATUS")
    public void updateStatus(long userId, int status, LoginPrincipal principal) {
        if (status != 0 && status != 1) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "状态取值非法");
        }
        if (principal.userId() == userId) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "不能修改当前登录账号的状态");
        }
        User user = requireUser(userId);
        if (hasRole(userId, RoleCodes.ADMIN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "管理员账号状态受保护，请先调整角色");
        }
        userMapper.update(null, new UpdateWrapper<User>()
                .eq("id", userId)
                .set("status", status));
        permissionCache.evict(userId);
        if (status == 0) {
            // 禁用：写标记让已签发 AT 立即失效 + 作废全部 RT
            jwtService.markUserDisabled(userId);
        } else {
            jwtService.clearUserDisabled(userId);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", user.getUsername());
        detail.put("status", status);
        auditService.record(principal, "user", status == 1 ? "ENABLE_USER" : "DISABLE_USER",
                "user:" + userId, detail);
    }

    /**
     * 管理员重置用户密码：指定新密码或生成临时密码；重置后置首登标记并作废全部 RT。
     * 管理员账号与当前登录账号受保护（走个人中心）。
     */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(module = "user", value = "RESET_USER_PASSWORD")
    public ResetPasswordResult resetPassword(long userId, ResetUserPasswordRequest request,
                                             LoginPrincipal principal) {
        if (principal.userId() == userId) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "请在个人中心修改当前账号密码");
        }
        User user = requireUser(userId);
        if (hasRole(userId, RoleCodes.ADMIN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "管理员账号密码请在个人中心维护");
        }
        String rawPassword = request == null ? null : request.getNewPassword();
        boolean generated = !StringUtils.hasText(rawPassword);
        String finalPassword;
        if (generated) {
            finalPassword = generateTemporaryPassword();
        } else {
            ensurePasswordStrong(rawPassword);
            finalPassword = rawPassword;
        }
        userMapper.update(null, new UpdateWrapper<User>()
                .eq("id", userId)
                .set("password", passwordEncoder.encode(finalPassword))
                .set("first_login", 1)
                .set("update_time", LocalDateTime.now()));
        jwtService.revokeAllRefreshTokens(userId);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", user.getUsername());
        detail.put("generated", generated);
        auditService.record(principal, "user", "RESET_USER_PASSWORD", "user:" + userId, detail);
        return new ResetPasswordResult(user.getUsername(),
                generated ? finalPassword : null, generated);
    }

    /** 12 位随机临时密码（必含字母与数字，满足 30013 强度口径） */
    private String generateTemporaryPassword() {
        String letters = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz";
        String digits = "23456789";
        String all = letters + digits;
        StringBuilder sb = new StringBuilder(TEMP_PASSWORD_LENGTH);
        sb.append(letters.charAt(RANDOM.nextInt(letters.length())));
        sb.append(digits.charAt(RANDOM.nextInt(digits.length())));
        while (sb.length() < TEMP_PASSWORD_LENGTH) {
            sb.append(all.charAt(RANDOM.nextInt(all.length())));
        }
        return sb.toString();
    }

    /** 角色分配（单角色/多角色均按传入集合重建；权限缓存即时失效） */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(module = "user", value = "ASSIGN_ROLES")
    public void updateRoles(long userId, List<String> roleCodes, LoginPrincipal principal) {
        if (principal.userId() == userId) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "不能修改当前登录账号的角色");
        }
        User user = requireUser(userId);
        if (hasRole(userId, RoleCodes.ADMIN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "管理员账号角色受保护（防锁死）");
        }
        List<String> codes = normalizeRoleCodes(roleCodes);
        if (codes.contains(RoleCodes.ADMIN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "不能分配管理员角色");
        }
        validateRolesExist(codes);
        List<String> before = rbacMapper.selectRoleCodes(userId);

        userRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>().eq(SysUserRole::getUserId, userId));
        insertRoles(userId, codes);
        permissionCache.evict(userId);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", user.getUsername());
        detail.put("before", before);
        detail.put("after", codes);
        auditService.record(principal, "user", "ASSIGN_ROLES", "user:" + userId, detail);
    }

    /** 新建用户（管理员）：账号唯一、密码强度、基础角色为 STUDENT/TEACHER、班级可选 */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(module = "user", value = "CREATE_USER")
    public AdminUserVO create(CreateUserRequest request, LoginPrincipal principal) {
        String username = request.getUsername().trim();
        if (userMapper.selectByUsername(username) != null) {
            throw new BusinessException(ErrorCode.USERNAME_REGISTERED);
        }
        ensurePasswordStrong(request.getPassword());
        String realName = request.getRealName().trim();
        if (realName.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "姓名不能为空");
        }
        String email = normalizeEmail(request.getEmail());
        String phone = normalizePhone(request.getPhone());
        Long classId = request.getClassId();
        ensureClassExists(classId);
        List<String> roleCodes = normalizeRoleCodes(request.getRoleCodes());
        if (roleCodes.contains(RoleCodes.ADMIN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "不能创建管理员角色账号");
        }
        validateRolesExist(roleCodes);

        User user = new User();
        user.setUsername(username);
        user.setPassword(passwordEncoder.encode(request.getPassword()));
        user.setRealName(realName);
        user.setEmail(email);
        user.setPhone(phone);
        user.setClassId(classId);
        user.setStatus(1);
        user.setFirstLogin(1);
        user.insertWithProtectedContacts(userMapper::insert);
        insertRoles(user.getId(), roleCodes);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", username);
        detail.put("realName", realName);
        detail.put("roleCodes", roleCodes);
        detail.put("classId", classId);
        auditService.record(principal, "user", "CREATE_USER", "user:" + user.getId(), detail);

        User created = userMapper.selectById(user.getId());
        return toVO(created, classNames(List.of(created)));
    }

    /**
     * 编辑用户全部资料（管理员）：账号/姓名/邮箱/手机/班级/状态/角色，可选重置密码。
     * 当前登录账号与 ADMIN 账号受保护；角色不允许分配 ADMIN。
     */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(module = "user", value = "UPDATE_USER")
    public AdminUserVO update(long userId, UpdateUserRequest request, LoginPrincipal principal) {
        User user = requireEditableUser(userId, principal);
        String username = checkedUsername(user, request);
        String realName = request.getRealName().trim();
        if (realName.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "姓名不能为空");
        }
        String email = normalizeEmail(request.getEmail());
        String phone = normalizePhone(request.getPhone());
        Long classId = request.getClassId();
        ensureClassExists(classId);

        int currentStatus = user.getStatus() == null ? 1 : user.getStatus();
        int nextStatus = request.getStatus() == null ? currentStatus : request.getStatus();
        if (nextStatus != 0 && nextStatus != 1) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "状态取值非法");
        }
        List<String> beforeRoles = rbacMapper.selectRoleCodes(userId);
        List<String> nextRoles = checkedRoles(request);
        String newPassword = request.getNewPassword();
        boolean passwordReset = StringUtils.hasText(newPassword);
        if (passwordReset) {
            ensurePasswordStrong(newPassword);
        }

        userMapper.update(null, new UpdateWrapper<User>()
                .eq("id", userId)
                .set("username", username)
                .set("real_name", realName)
                .set("email", com.aies.security.ContactCipher.encode("email", email))
                .set("phone", com.aies.security.ContactCipher.encode("phone", phone))
                .set("class_id", classId)
                .set("status", nextStatus));
        updateCredentialsAndRoles(userId, newPassword, passwordReset, nextRoles);
        permissionCache.evict(userId);
        boolean disabledNow = nextStatus == 0 && currentStatus != 0;
        if (passwordReset || disabledNow) {
            jwtService.revokeAllRefreshTokens(userId);
        }

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("userId", userId);
        detail.put("username", change(user.getUsername(), username));
        detail.put("realName", change(user.getRealName(), realName));
        detail.put("email", change(maskEmail(user.getEmail()), maskEmail(email)));
        detail.put("phone", change(maskPhone(user.getPhone()), maskPhone(phone)));
        detail.put("classId", change(user.getClassId(), classId));
        detail.put("status", change(currentStatus, nextStatus));
        if (nextRoles != null) {
            detail.put("roleCodes", change(beforeRoles, nextRoles));
        }
        if (passwordReset) {
            detail.put("passwordReset", true);
        }
        auditService.record(principal, "user", "UPDATE_USER", "user:" + userId, detail);

        User updated = userMapper.selectById(userId);
        return toVO(updated, classNames(List.of(updated)));
    }

    /** 删除用户（管理员）：自删/管理员/存在业务数据或审计记录时拒绝（建议改为禁用） */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(module = "user", value = "DELETE_USER")
    public void delete(long userId, LoginPrincipal principal) {
        if (principal.userId() == userId) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "不能删除当前登录账号");
        }
        User user = requireUser(userId);
        if (hasRole(userId, RoleCodes.ADMIN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "管理员账号受保护，不能删除");
        }
        long dependencies = auditLogMapper.selectCount(new LambdaQueryWrapper<AuditLog>()
                        .eq(AuditLog::getOperatorId, userId))
                + classMapper.selectCount(new LambdaQueryWrapper<SysClass>()
                        .eq(SysClass::getTeacherId, userId))
                + taskMapper.selectCount(new LambdaQueryWrapper<Task>()
                        .eq(Task::getTeacherId, userId))
                + submissionMapper.selectCount(new LambdaQueryWrapper<Submission>()
                        .eq(Submission::getStudentId, userId))
                + evaluationHistoryMapper.selectCount(new LambdaQueryWrapper<EvaluationHistory>()
                        .eq(EvaluationHistory::getReviewerId, userId))
                + evaluationResultMapper.selectCount(new LambdaQueryWrapper<EvaluationResult>()
                        .eq(EvaluationResult::getReviewerId, userId));
        if (dependencies > 0) {
            throw new BusinessException(ErrorCode.PARAM_ERROR,
                    "该用户存在业务数据或审计记录，不能删除，请改为禁用");
        }
        try {
            userRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>()
                    .eq(SysUserRole::getUserId, userId));
            userMapper.deleteById(userId);
        } catch (DataIntegrityViolationException e) {
            throw new BusinessException(ErrorCode.PARAM_ERROR,
                    "该用户存在关联数据，不能删除，请改为禁用");
        }
        permissionCache.evict(userId);
        jwtService.revokeAllRefreshTokens(userId);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", user.getUsername());
        detail.put("realName", user.getRealName());
        auditService.record(principal, "user", "DELETE_USER", "user:" + userId, detail);
    }

    /** 删除前影响快照：管理端据此决定普通删除或二次确认强制清理 */
    public UserDeletionImpactVO deletionImpact(long userId, LoginPrincipal principal) {
        User user = requireUser(userId);
        List<String> roles = rbacMapper.selectRoleCodes(userId);
        boolean self = principal.userId() == userId;
        boolean admin = roles != null && roles.contains(RoleCodes.ADMIN);
        boolean protectedAccount = self || admin;
        String reason = self ? "不能删除当前登录账号"
                : admin ? "管理员账号受保护，不能删除" : "";
        return userCascadeService.impact(user, roles == null ? List.of() : roles,
                protectedAccount, reason);
    }

    /** 强制删除：二次确认后清理该用户关联记录，再删除账号（整事务） */
    @Transactional(rollbackFor = Exception.class)
    @OperationLog(module = "user", value = "FORCE_DELETE_USER")
    public void forceDelete(long userId, LoginPrincipal principal) {
        if (principal.userId() == userId) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "不能删除当前登录账号");
        }
        User user = requireUser(userId);
        List<String> roles = rbacMapper.selectRoleCodes(userId);
        if (roles != null && roles.contains(RoleCodes.ADMIN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "管理员账号受保护，不能删除");
        }
        UserDeletionImpactVO impact = userCascadeService.impact(user,
                roles == null ? List.of() : roles, false, "");
        userCascadeService.forceDelete(userId);
        permissionCache.evict(userId);
        jwtService.revokeAllRefreshTokens(userId);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", user.getUsername());
        detail.put("realName", user.getRealName());
        detail.put("impact", impact);
        auditService.record(principal, "user", "FORCE_DELETE_USER", "user:" + userId, detail);
    }

    /** 教师下拉（班级管理绑定授课教师） */
    public List<AdminTeacherVO> teachers() {
        SysRole teacherRole = roleMapper.selectOne(new LambdaQueryWrapper<SysRole>()
                .eq(SysRole::getRoleCode, RoleCodes.TEACHER));
        if (teacherRole == null) {
            return List.of();
        }
        List<Long> ids = userRoleMapper.selectList(new LambdaQueryWrapper<SysUserRole>()
                        .eq(SysUserRole::getRoleId, teacherRole.getId()))
                .stream().map(SysUserRole::getUserId).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        return userMapper.selectBatchIds(ids).stream()
                .sorted(Comparator.comparing(User::getRealName, Comparator.nullsLast(String::compareTo)))
                .map(user -> new AdminTeacherVO(user.getId(), user.getUsername(), user.getRealName()))
                .toList();
    }

    private void ensurePasswordStrong(String password) {
        if (password == null || !password.matches(PASSWORD_REGEX)) {
            throw new BusinessException(ErrorCode.PASSWORD_WEAK);
        }
    }

    private String normalizeEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return null;
        }
        String value = email.trim();
        if (!value.matches(EMAIL_REGEX)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "邮箱格式不正确");
        }
        return value;
    }

    private String normalizePhone(String phone) {
        if (!StringUtils.hasText(phone)) {
            return null;
        }
        String value = phone.trim();
        if (!value.matches(PHONE_REGEX)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "手机号格式不正确");
        }
        return value;
    }

    private void ensureClassExists(Long classId) {
        if (classId != null && classMapper.selectById(classId) == null) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "班级不存在");
        }
    }

    private List<String> normalizeRoleCodes(List<String> roleCodes) {
        List<String> codes = roleCodes.stream().filter(StringUtils::hasText)
                .map(String::trim).distinct().toList();
        if (!codes.contains(RoleCodes.STUDENT) && !codes.contains(RoleCodes.TEACHER)
                && !codes.contains(RoleCodes.ADMIN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "请保留学生或教师基础角色");
        }
        return codes;
    }

    /** 防止角色在校验后被移除，导致 INSERT SELECT 静默写入零行。 */
    private void insertRoles(long userId, List<String> codes) {
        for (String code : codes) {
            if (rbacMapper.insertUserRole(userId, code) != 1) {
                throw new BusinessException(ErrorCode.PARAM_ERROR, "角色已变更，请刷新后重试");
            }
        }
    }

    private void validateRolesExist(List<String> codes) {
        List<SysRole> roles = roleMapper.selectList(new LambdaQueryWrapper<SysRole>()
                .in(SysRole::getRoleCode, codes));
        Set<String> existing = roles.stream().map(SysRole::getRoleCode).collect(Collectors.toSet());
        List<String> missing = codes.stream().filter(code -> !existing.contains(code)).toList();
        if (!missing.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "角色不存在：" + String.join(",", missing));
        }
    }

    private Map<String, Object> change(Object before, Object after) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("before", before);
        map.put("after", after);
        return map;
    }

    private String maskEmail(String email) {
        if (!StringUtils.hasText(email)) {
            return "";
        }
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***";
        }
        return email.charAt(0) + "***" + email.substring(at);
    }

    private String maskPhone(String phone) {
        if (!StringUtils.hasText(phone) || phone.length() < PHONE_PREFIX + PHONE_SUFFIX) {
            return "";
        }
        return phone.substring(0, PHONE_PREFIX) + "****" + phone.substring(phone.length() - PHONE_SUFFIX);
    }

    private User requireUser(long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        return user;
    }

    private boolean hasRole(long userId, String roleCode) {
        return rbacMapper.selectRoleCodes(userId).contains(roleCode);
    }

    private AdminUserVO toVO(User user, Map<Long, String> classNames) {
        return toVO(user, classNames, rbacMapper.selectRoleCodes(user.getId()));
    }

    private AdminUserVO toVO(User user, Map<Long, String> classNames, List<String> roleCodes) {
        return new AdminUserVO(user.getId(), user.getUsername(), user.getRealName(), user.getPhone(),
                user.getEmail(), user.getClassId(),
                user.getClassId() == null ? null : classNames.get(user.getClassId()),
                user.getStatus(), user.getFirstLogin(), roleCodes, user.getCreateTime());
    }

    /** 批量装配角色：一次 IN 查询替代逐行 selectRoleCodes（列表分页 ≤100 行） */
    private Map<Long, List<String>> roleCodesByUser(List<User> users) {
        List<Long> userIds = users.stream().map(User::getId).toList();
        if (userIds.isEmpty()) {
            return Map.of();
        }
        return rbacMapper.selectRoleCodesByUserIds(userIds).stream()
                .collect(Collectors.groupingBy(
                        row -> ((Number) row.get("userId")).longValue(),
                        Collectors.mapping(row -> String.valueOf(row.get("roleCode")),
                                Collectors.toList())));
    }

    private Map<Long, String> classNames(List<User> users) {
        List<Long> classIds = users.stream().map(User::getClassId)
                .filter(java.util.Objects::nonNull).distinct().toList();
        if (classIds.isEmpty()) {
            return Map.of();
        }
        return classMapper.selectBatchIds(classIds).stream()
                .collect(Collectors.toMap(SysClass::getId, SysClass::getClassName,
                        (left, right) -> left));
    }

    private Page<AdminUserVO> emptyPage(long page, long size) {
        Page<AdminUserVO> empty = new Page<>(page, size, 0);
        empty.setRecords(new ArrayList<>());
        return empty;
    }

    private String checkedUsername(User user, UpdateUserRequest request) {
        String username = StringUtils.hasText(request.getUsername())
                ? request.getUsername().trim() : user.getUsername();
        if (!username.equals(user.getUsername())) {
            if (!username.matches(USERNAME_REGEX)) {
                throw new BusinessException(ErrorCode.PARAM_ERROR,
                        "学号/工号需为4-20位字母、数字或下划线");
            }
            User existing = userMapper.selectByUsername(username);
            if (existing != null && !existing.getId().equals(user.getId())) {
                throw new BusinessException(ErrorCode.USERNAME_REGISTERED);
            }
        }
        return username;
    }

    private List<String> checkedRoles(UpdateUserRequest request) {
        List<String> nextRoles = request.getRoleCodes() == null
                ? null : normalizeRoleCodes(request.getRoleCodes());
        if (nextRoles != null) {
            if (nextRoles.contains(RoleCodes.ADMIN)) {
                throw new BusinessException(ErrorCode.PARAM_ERROR, "不能分配管理员角色");
            }
            validateRolesExist(nextRoles);
        }
        return nextRoles;
    }

    private void updateCredentialsAndRoles(long userId, String newPassword, boolean passwordReset,
                                           List<String> nextRoles) {
        if (passwordReset) {
            userMapper.update(null, new UpdateWrapper<User>()
                    .eq("id", userId)
                    .set("password", passwordEncoder.encode(newPassword))
                    .set("first_login", 1)
                    .set("update_time", LocalDateTime.now()));
        }
        if (nextRoles != null) {
            userRoleMapper.delete(new LambdaQueryWrapper<SysUserRole>()
                    .eq(SysUserRole::getUserId, userId));
            insertRoles(userId, nextRoles);
        }
    }

    private User requireEditableUser(long userId, LoginPrincipal principal) {
        User user = requireUser(userId);
        if (hasRole(userId, RoleCodes.ADMIN)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "管理员账号资料请在个人中心维护");
        }
        if (principal.userId() == userId) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "不能修改当前登录账号的资料");
        }
        return user;
    }
}
