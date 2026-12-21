package com.aies.controller;

import com.aies.dto.UpdateProfileRequest;
import com.aies.exception.ApiExceptionHandler;
import com.aies.security.DecryptRequestBodyAdvice;
import com.aies.security.LoginPrincipal;
import com.aies.security.PayloadCipher;
import com.aies.security.ProfileEnvelope;
import com.aies.service.ProfileService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * PUT /api/profile 的接口级回归：验证 @DecryptField 在真实 MVC 链路上
 * “反序列化 → 解密 → @Valid 校验”的顺序，且明文兼容、非法密文被拦。
 */
class ProfileDecryptControllerTest {

    private final PayloadCipher cipher = new PayloadCipher("unit-test-payload-secret");

    private ProfileService profileService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        profileService = mock(ProfileService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new ProfileController(profileService, mock(ProfileEnvelope.class)))
                .setControllerAdvice(new ApiExceptionHandler(), new DecryptRequestBodyAdvice(cipher, false))
                .setMessageConverters(new MappingJackson2HttpMessageConverter())
                .build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new LoginPrincipal(2L, "jti", "raw", "STUDENT", Long.MAX_VALUE), null, List.of()));
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void encryptedPhoneIsDecryptedBeforeValidation() throws Exception {
        String body = "{\"realName\":\"周洋\",\"phone\":\"" + cipher.encrypt("13800138000") + "\"}";

        mockMvc.perform(put("/api/profile").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<UpdateProfileRequest> captor = ArgumentCaptor.forClass(UpdateProfileRequest.class);
        verify(profileService).updateProfile(captor.capture(), any(LoginPrincipal.class));
        assertThat(captor.getValue().getPhone()).isEqualTo("13800138000");
    }

    @Test
    void plainPhoneStillAcceptedInCompatibleMode() throws Exception {
        String body = "{\"realName\":\"周洋\",\"phone\":\"13900001111\"}";

        mockMvc.perform(put("/api/profile").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        ArgumentCaptor<UpdateProfileRequest> captor = ArgumentCaptor.forClass(UpdateProfileRequest.class);
        verify(profileService).updateProfile(captor.capture(), any(LoginPrincipal.class));
        assertThat(captor.getValue().getPhone()).isEqualTo("13900001111");
    }

    @Test
    void invalidCipherTextIsRejectedWith400() throws Exception {
        String body = "{\"realName\":\"周洋\",\"phone\":\"v1:not-a-valid-payload\"}";

        mockMvc.perform(put("/api/profile").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(30000));

        verifyNoInteractions(profileService);
    }

    @Test
    void decryptedValueStillGoesThroughPatternValidation() throws Exception {
        String body = "{\"realName\":\"周洋\",\"phone\":\"" + cipher.encrypt("12345") + "\"}";

        mockMvc.perform(put("/api/profile").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("手机号格式不正确"));

        verifyNoInteractions(profileService);
    }
}
