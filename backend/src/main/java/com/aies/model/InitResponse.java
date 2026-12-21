package com.aies.model;

import java.util.List;

/**
 * 初始化分片上传的响应。
 * uploadedChunks 是服务端已落盘的分片序号 —— 断点续传的核心：
 * 客户端刷新页面 / 暂停后恢复时，根据它跳过已传分片，只传缺的部分。
 *
 * @param uploadId 上传会话标识
 * @param fileName 文件名
 * @param fileSize 文件字节数
 * @param totalChunks 分片总数
 * @param uploadedChunks 已上传的分片序号
 */
public record InitResponse(
        String uploadId,
        String fileName,
        long fileSize,
        int totalChunks,
        List<Integer> uploadedChunks) {
}
