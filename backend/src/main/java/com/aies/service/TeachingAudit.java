package com.aies.service;

import com.aies.dto.EvaluationVO;
import com.aies.dto.SubmissionVO;
import com.aies.dto.TaskVO;
import com.aies.entity.EvaluationResult;
import com.aies.mapper.SubmissionMapper;
import com.aies.security.LoginPrincipal;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** 教学操作只保留关联编号与状态，禁止序列化入参、文件、评语和申诉正文。 */
final class TeachingAudit {
    private TeachingAudit() {
    }

    static boolean isAutomatic(String action) {
        return "AI_RESULT".equals(action) || "AI_FAILED".equals(action);
    }

    static void write(Object[] args, OperationLog log, Object result, Throwable failure,
                      Map<String, Object> links, AdminAuditService writer, ObjectProvider<SubmissionMapper> submissions) {
        var fields = new LinkedHashMap<String, Object>();
        Long id = args[0] instanceof Long key ? key : null;
        String target = log.target();
        if (id != null) {
            fields.put(target + "Id", id);
        }
        if (failure != null) {
            fields.put("outcome", "FAILURE");
            fields.put("exception", failure.getClass().getSimpleName());
        } else {
            fields.putAll(links);
        }
        if (isAutomatic(log.value())) {
            automatic(id, result, fields, writer, submissions.getObject());
            return;
        }
        var actor = Arrays.stream(args).filter(LoginPrincipal.class::isInstance)
                .map(LoginPrincipal.class::cast).findFirst().orElseThrow();
        String action = log.value();
        if (result instanceof TaskVO task) {
            id = task.getId();
            fields.put("taskId", id);
            fields.put("classId", task.getClassId());
            fields.put("status", task.getStatus());
        } else if (result instanceof SubmissionVO work) {
            id = work.getId();
            target = "submission";
            fields.put("submissionId", id);
            fields.put("parseStatus", work.getParseStatus());
        } else if (result instanceof EvaluationVO evaluation) {
            fields.put("submissionId", evaluation.getSubmissionId());
            if (evaluation.getTaskId() != null) {
                fields.put("taskId", evaluation.getTaskId());
            }
            fields.put("version", evaluation.getCurrentVersionNo());
            fields.put("status", evaluation.getStatus());
            if (links.containsKey("appealId")) {
                action = "APPEAL_RESOLVE";
            }
        } else if (result instanceof EvaluationAppealService.AppealResult appeal) {
            id = appeal.appealId();
            target = "appeal";
            fields.put("appealId", id);
            fields.put("assignedTeacherId", appeal.assignedTeacherId());
        } else if ("RETURN_DECIDE".equals(action)) {
            fields.put("approved", args[1]);
        }
        writer.record(actor, log.module(), action, id == null ? target : target + ":" + id, fields);
    }

    private static void automatic(long submissionId, Object result, Map<String, Object> fields,
                                  AdminAuditService writer, SubmissionMapper submissions) {
        var work = submissions.selectById(submissionId);
        if (work == null) {
            return;
        }
        // 现有表强制关联用户。后台任务关联作业所属账号，实际执行者单独标识。
        fields.put("executor", "SYSTEM_AI");
        fields.put("studentId", work.getStudentId());
        fields.put("taskId", work.getTaskId());
        boolean done = false;
        if (result instanceof EvaluationResult evaluation) {
            fields.put("evaluationId", evaluation.getId());
            fields.put("status", evaluation.getStatus());
            fields.put("version", evaluation.getCurrentVersionNo());
            fields.put("evaluationTraceId", evaluation.getTraceId());
            fields.put("errorCode", evaluation.getErrorCode());
            done = "AI_DONE".equals(evaluation.getStatus());
        }
        fields.put("outcome", done ? "SUCCESS" : "FAILURE");
        writer.append(work.getStudentId(), "evaluation", done ? "AI_RESULT" : "AI_FAILED",
                "submission:" + submissionId, fields);
    }
}
