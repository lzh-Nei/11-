package com.aies.service;

import com.aies.entity.AuditLog;
import com.aies.log.LogSanitizer;
import com.aies.mapper.AuditLogMapper;
import com.aies.security.LoginPrincipal;
import com.aies.security.PrincipalUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 审计留痕统一写入口（S-09 仅追加；UC-32/33/34/35/40）。
 *
 * <p>管理端写操作、个人资料自助修改、教师重评与MQ重放等关键动作都经此处落 audit_log，
 * 避免各处重复拼装实体。detail 以 JSON 串落库（审计表 detail 为 JSON 列）并统一脱敏；
 * IP 取请求上下文，非 Web 场景允许为空；写入失败只降级 WARN，绝不反噬业务。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAuditService {

    private final AuditLogMapper auditLogMapper;
    private final ObjectMapper objectMapper;

    public void record(LoginPrincipal principal, String module, String action,
                       String target, Map<String, Object> detail) {
        append(principal.userId(), module, action, target, detail);
    }

    void append(long operatorId, String module, String action, String target, Map<String, Object> detail) {
        AuditLog audit = new AuditLog();
        audit.setOperatorId(operatorId);
        audit.setModule(module);
        audit.setAction(action);
        audit.setTarget(target);
        audit.setDetail(buildDetail(action, target, OperationAuditConfig.enrich(detail)));
        audit.setIp(PrincipalUtils.clientIp());
        try {
            auditLogMapper.insert(audit);
        } catch (RuntimeException e) {
            // 审计子系统故障不得反噬业务写操作：降级为 WARN，保留动作信息供人工追溯
            log.warn("审计写入失败（已降级，不影响业务）: action={}, target={}, err={}",
                    action, target, e.getClass().getSimpleName());
        }
    }

    /** 明细序列化并脱敏（手机号/邮箱/口令类字段），失败时返回 null 不阻断审计主体 */
    private String buildDetail(String action, String target, Map<String, Object> detail) {
        if (detail == null) {
            return null;
        }
        try {
            return LogSanitizer.sanitize(objectMapper.writeValueAsString(detail));
        } catch (JsonProcessingException e) {
            log.warn("审计明细序列化失败（action={}, target={}）", action, target);
            return null;
        }
    }
}
