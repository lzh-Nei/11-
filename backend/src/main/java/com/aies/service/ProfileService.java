package com.aies.service;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.dto.UpdateProfileRequest;
import com.aies.dto.UserVO;
import com.aies.entity.User;
import com.aies.mapper.RbacMapper;
import com.aies.mapper.UserMapper;
import com.aies.security.LoginPrincipal;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 个人资料自助服务（个人中心）：姓名/手机号更新 + 审计留痕。
 *
 * <p>邮箱与用户名不可自助变更；手机号可清空（传空串）。更新仅写 real_name/phone，
 * 不触碰密码、状态、角色。审计明细的 PII 由 {@link AdminAuditService} 统一脱敏落库。</p>
 */
@Service
@RequiredArgsConstructor
public class ProfileService {
    private static final String PHONE_REGEX = "^1[3-9]\\d{9}$";

    private final UserMapper userMapper;
    private final RbacMapper rbacMapper;
    private final AdminAuditService auditService;

    @Transactional(rollbackFor = Exception.class)
    public UserVO updateProfile(UpdateProfileRequest request, LoginPrincipal principal) {
        long userId = principal.userId();
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        String realName = request.getRealName() == null ? "" : request.getRealName().trim();
        if (realName.isEmpty()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "姓名不能为空");
        }
        String rawPhone = request.getPhone() == null ? "" : request.getPhone().trim();
        if (!rawPhone.isEmpty() && !rawPhone.matches(PHONE_REGEX)) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "手机号格式不正确");
        }
        String phone = rawPhone.isEmpty() ? null : rawPhone;
        String beforeName = user.getRealName();
        String beforePhone = user.getPhone();

        userMapper.update(null, new UpdateWrapper<User>()
                .eq("id", userId)
                .set("real_name", realName)
                .set("phone", com.aies.security.ContactCipher.encode("phone", phone)));

        audit(principal, beforeName, beforePhone, realName, phone);

        User updated = userMapper.selectById(userId);
        return UserVO.from(updated, rbacMapper.selectRoleCodes(userId), rbacMapper.selectPermCodes(userId));
    }

    /** S-09 留痕：明细交给审计服务统一序列化并按手机号规则脱敏 */
    private void audit(LoginPrincipal principal, String beforeName, String beforePhone,
                       String afterName, String afterPhone) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("realNameBefore", beforeName);
        detail.put("realNameAfter", afterName);
        detail.put("phoneBefore", beforePhone == null ? "" : beforePhone);
        detail.put("phoneAfter", afterPhone == null ? "" : afterPhone);
        auditService.record(principal, "user", "UPDATE_PROFILE",
                "user:" + principal.userId(), detail);
    }
}
