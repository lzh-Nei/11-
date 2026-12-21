package com.aies.controller;

import com.aies.common.Result;
import com.aies.dto.SubmissionVO;
import com.aies.security.PrincipalUtils;
import com.aies.service.SubmissionParts;
import com.aies.service.SubmissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/** 分片只负责文件传输。最终提交复用原有任务权限、内容校验、事务与评分流程。 */
@RestController
@RequestMapping("/api/submissions/parts")
@PreAuthorize("hasAuthority('submission:upload')")
@RequiredArgsConstructor
public class SubmissionPartsController {
    private final SubmissionParts parts;
    private final SubmissionService submissions;

    @PostMapping("/init")
    public Result<SubmissionParts.Progress> init(@RequestBody SubmissionParts.Manifest manifest) throws IOException {
        return Result.success(parts.inspect(PrincipalUtils.current().userId(), manifest, false));
    }

    @PostMapping("/chunk")
    public Result<Void> chunk(@RequestParam String hash, @RequestParam int size, @RequestParam int index,
                              @RequestParam String partHash, @RequestParam MultipartFile file) throws IOException {
        parts.put(PrincipalUtils.current().userId(), hash, size, index, partHash, file);
        return Result.success();
    }

    @PostMapping("/complete")
    public Result<SubmissionParts.Progress> complete(@RequestBody SubmissionParts.Manifest manifest)
            throws IOException {
        return Result.success(parts.inspect(PrincipalUtils.current().userId(), manifest, true));
    }

    @PostMapping("/submit")
    public Result<SubmissionVO> submit(@RequestParam long taskId, @RequestParam String hash, @RequestParam int size,
                                       @RequestParam String name, @RequestParam String mime) throws IOException {
        var user = PrincipalUtils.current();
        var file = parts.materialize(user.userId(), hash, size, name, mime);
        return Result.success(submissions.submit(taskId, file, user));
    }
}
