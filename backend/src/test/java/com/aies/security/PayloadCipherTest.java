package com.aies.security;

import com.aies.common.BusinessException;
import com.aies.dto.UpdateProfileRequest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PayloadCipherTest {

    /** enforce=true：带注解字段只接受密文 */
    private final PayloadCipher cipher = new PayloadCipher("unit-test-payload-secret");

    /** 模拟带 List 字段的真实 DTO：不允许反射进 ArrayList 内部 */
    static class ListBody {
        private final List<String> roleIds = new ArrayList<>(List.of("1", "2"));
    }

    /** 模拟嵌套 DTO：内层字段也要被扫到 */
    static class NestedBody {
        private final UpdateProfileRequest profile = new UpdateProfileRequest();
    }

    @Test
    void encryptAndDecryptRoundTrip() {
        String encrypted = cipher.encrypt("13800138000");

        assertThat(cipher.isEncrypted(encrypted)).isTrue();
        assertThat(encrypted).doesNotContain("13800138000");
        assertThat(cipher.decrypt(encrypted)).isEqualTo("13800138000");
    }

    @Test
    void encryptTwiceProducesDifferentCipherText() {
        assertThat(cipher.encrypt("13800138000")).isNotEqualTo(cipher.encrypt("13800138000"));
    }

    @Test
    void adviceDecryptsMarkedFieldBeforeValidation() {
        DecryptRequestBodyAdvice advice = new DecryptRequestBodyAdvice(cipher, true);
        UpdateProfileRequest request = new UpdateProfileRequest();
        request.setPhone(cipher.encrypt("13800138000"));

        Object body = advice.afterBodyRead(request, null, null, null, null);

        assertThat(((UpdateProfileRequest) body).getPhone()).isEqualTo("13800138000");
    }

    @Test
    void enforceRejectsPlaintext() {
        DecryptRequestBodyAdvice advice = new DecryptRequestBodyAdvice(cipher, true);
        UpdateProfileRequest request = new UpdateProfileRequest();
        request.setPhone("13800138000");

        assertThatThrownBy(() -> advice.afterBodyRead(request, null, null, null, null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("必须加密传输");
    }

    @Test
    void compatibleModeKeepsPlaintext() {
        DecryptRequestBodyAdvice advice = new DecryptRequestBodyAdvice(cipher, false);
        UpdateProfileRequest request = new UpdateProfileRequest();
        request.setPhone("13800138000");

        Object body = advice.afterBodyRead(request, null, null, null, null);

        assertThat(((UpdateProfileRequest) body).getPhone()).isEqualTo("13800138000");
    }

    @Test
    void tamperedCipherTextIsRejected() {
        String encrypted = cipher.encrypt("13800138000");
        String tampered = encrypted.substring(0, encrypted.length() - 4) + "AAAA";

        assertThatThrownBy(() -> cipher.decrypt(tampered))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bodyWithListFieldIsScannedSafely() {
        DecryptRequestBodyAdvice advice = new DecryptRequestBodyAdvice(cipher, false);
        ListBody body = new ListBody();

        Object result = advice.afterBodyRead(body, null, null, null, null);

        assertThat(result).isSameAs(body);
        assertThat(body.roleIds).containsExactly("1", "2");
    }

    @Test
    void nestedDtoFieldIsDecrypted() {
        DecryptRequestBodyAdvice advice = new DecryptRequestBodyAdvice(cipher, true);
        NestedBody body = new NestedBody();
        body.profile.setPhone(cipher.encrypt("13900001111"));

        advice.afterBodyRead(body, null, null, null, null);

        assertThat(body.profile.getPhone()).isEqualTo("13900001111");
    }
}
