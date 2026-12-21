package com.aies.security;

import com.aies.controller.ProfileController;
import com.aies.service.ProfileService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ProfileEnvelopeTest {
    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @SuppressWarnings("unchecked")
    void validatesPlainDtoAfterOpeningEnvelope() throws Exception {
        var user = new LoginPrincipal(42, "session", "", "STUDENT", Long.MAX_VALUE);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var mapper = new ObjectMapper();
        var advice = new ProfileEnvelope(redis, mapper);
        var service = mock(ProfileService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new ProfileController(service, advice))
                .setControllerAdvice(advice).build();
        for (String name : new String[]{"", "示例"}) {
            var ticket = advice.issue();
            String id = ticket.get("id");
            String key = ticket.get("key");
            String slot = "aies:profile:42:session:" + id;
            verify(values).set(slot, key, Duration.ofSeconds(60));
            when(values.getAndDelete(slot)).thenReturn(key);
            String data = SecretBox.seal(key, "profile:v1:" + id, mapper.writeValueAsBytes(Map.of("realName", name)));
            var request = put("/api/profile/secure").contentType("application/json")
                    .content(mapper.writeValueAsBytes(Map.of("data", data, "id", id)));
            mvc.perform(request).andExpect(name.isEmpty() ? status().isBadRequest() : status().isOk());
            verify(values).getAndDelete(slot);
            if (name.isEmpty()) {
                verifyNoInteractions(service);
            }
        }
        verify(service).updateProfile(argThat(dto -> "示例".equals(dto.getRealName())), eq(user));
    }
}
