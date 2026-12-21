package com.aies.service;

import com.aies.common.RoleCodes;
import com.aies.common.BusinessException;
import com.aies.common.ErrorCode;
import com.aies.entity.Submission;
import com.aies.entity.SysClass;
import com.aies.entity.User;
import com.aies.mapper.SubmissionMapper;
import com.aies.mapper.SysClassMapper;
import com.aies.mapper.UserMapper;
import com.aies.model.FileMeta;
import com.aies.model.FileMetaVO;
import com.aies.security.LoginPrincipal;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 文件中心聚合：文件列表补上传者姓名/班级，管理员移除文件。
 */
@Service
@RequiredArgsConstructor
public class FileCenterService {


    private final FileStoreService store;
    private final SubmissionMapper submissionMapper;
    private final UserMapper userMapper;
    private final SysClassMapper classMapper;
    private final AdminAuditService auditService;

    /** 已入库文件列表（仅管理员；上传者优先取上传元数据，历史文件回查提交记录）。 */
    public List<FileMetaVO> listFiles(LoginPrincipal principal) throws IOException {
        requireAdmin(principal);
        Map<String, FileMeta> entries = new LinkedHashMap<>();
        store.listFiles().forEach(file -> entries.put(file.id(), file));
        Map<String, Long> submissionIds = new HashMap<>(entries.size());
        Map<String, Long> submissionUploaders = new HashMap<>(entries.size());
        List<Submission> submissions = submissionMapper.selectList(new LambdaQueryWrapper<Submission>()
                .isNotNull(Submission::getFileKey));
        if (submissions != null) {
            for (Submission submission : submissions) {
                String key = submission.getFileKey();
                if (key == null || store.isHidden(key)) {
                    continue;
                }
                submissionUploaders.putIfAbsent(key, submission.getStudentId());
                submissionIds.putIfAbsent(key, submission.getId());
                entries.putIfAbsent(key, new FileMeta(key, submission.getFileName(), submission.getFileSize(),
                        null, submission.getCreateTime().toString(), submission.getStudentId()));
            }
        }

        Set<Long> uploaderIds = entries.values().stream()
                .map(meta -> meta.uploaderId() != null
                        ? meta.uploaderId() : submissionUploaders.get(meta.id()))
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, User> users = uploaderIds.isEmpty() ? Map.of()
                : userMapper.selectBatchIds(new ArrayList<>(uploaderIds)).stream()
                        .collect(Collectors.toMap(User::getId, Function.identity(),
                                (left, right) -> left));
        Set<Long> classIds = users.values().stream()
                .map(User::getClassId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<Long, SysClass> classes = classIds.isEmpty() ? Map.of()
                : classMapper.selectBatchIds(new ArrayList<>(classIds)).stream()
                        .collect(Collectors.toMap(SysClass::getId, Function.identity(),
                                (left, right) -> left));

        List<FileMetaVO> result = new ArrayList<>();
        for (FileMeta meta : entries.values()) {
            Long uploaderId = meta.uploaderId() != null
                    ? meta.uploaderId() : submissionUploaders.get(meta.id());
            User user = uploaderId == null ? null : users.get(uploaderId);
            SysClass clazz = (user == null || user.getClassId() == null)
                    ? null : classes.get(user.getClassId());
            String uploaderName = user == null ? null
                    : (user.getRealName() == null || user.getRealName().isBlank()
                            ? user.getUsername() : user.getRealName());
            result.add(new FileMetaVO(meta.id(), meta.name(), meta.size(), meta.uploadTime(),
                    uploaderId, uploaderName, clazz == null ? null : clazz.getClassName(),
                    submissionIds.get(meta.id())));
        }
        return result;
    }

    /** 管理员删除/移除文件：被提交引用的文件软删除，保留原件避免下载链接失效。 */
    public void delete(String id, LoginPrincipal principal) throws IOException {
        if (!RoleCodes.ADMIN.equals(principal.role())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        FileMeta meta = store.getMeta(id);
        long referenced = submissionMapper.selectCount(new LambdaQueryWrapper<Submission>()
                .eq(Submission::getFileKey, id));
        String action;
        if (referenced > 0) {
            store.hide(id);
            action = "HIDE_FILE";
        } else {
            store.delete(id);
            action = "DELETE_FILE";
        }
        auditService.record(principal, "system", action, "file:" + id,
                Map.of("fileName", meta.name(), "size", meta.size(), "referenced", referenced > 0));
    }

    private void requireAdmin(LoginPrincipal principal) {
        if (!RoleCodes.ADMIN.equals(principal.role())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
    }
}
