package com.aies.model;

/**
 * 分片上传会话信息（持久化为 upload.json），合并时需要总分片数等信息。
 *
 * @param fileName 文件名
 * @param fileSize 文件大小
 * @param totalChunks 分块总数
 * @param chunkSize chunkSize 字段
 * @param uploaderId 上传者 ID
 */
public record UploadSession(String fileName, long fileSize, int totalChunks, long chunkSize,
                            Long uploaderId) {
}
