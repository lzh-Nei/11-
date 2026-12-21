package com.aies.controller;

import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.common.PermissionConstants;
import com.aies.common.Result;
import com.aies.dto.UpdateProfileRequest;
import com.aies.dto.UserVO;
import com.aies.security.PrincipalUtils;
import com.aies.security.EncryptedBody;
import com.aies.security.ProfileEnvelope;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import com.aies.service.ProfileService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 个人资料自助接口（个人中心）：三角色均可用（user:me）。
 *
 * <p>仅允许修改姓名与手机号；用户名/邮箱/角色/状态不在此接口暴露。</p>
 */
@RestController
@RequestMapping("/api/profile")
@RequiredArgsConstructor
@Validated
public class ProfileController {

    private final ProfileService profileService;
    private final ProfileEnvelope envelope;

    @org.springframework.beans.factory.annotation.Value("${aies.require-encrypted-profile:false}")
    private boolean requireEncryption;

    @PreAuthorize("hasAuthority('" + PermissionConstants.USER_ME + "')")
    @PostMapping("/key")
    public ResponseEntity<Result<Map<String, String>>> key() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(envelope.issue()));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.USER_ME + "')")
    @PutMapping("/secure")
    public Result<UserVO> secure(@EncryptedBody @Valid @RequestBody UpdateProfileRequest request) {
        return Result.success(profileService.updateProfile(request, PrincipalUtils.current()));
    }

    @PreAuthorize("hasAuthority('" + PermissionConstants.USER_ME + "')")
    @PutMapping
    public Result<UserVO> update(@Valid @RequestBody UpdateProfileRequest request) {
        if (requireEncryption) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "请通过安全连接使用加密资料接口");
        }
        return Result.success(profileService.updateProfile(request, PrincipalUtils.current()));
    }
}
