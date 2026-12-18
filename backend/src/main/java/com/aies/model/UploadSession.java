package com.aies.model;

/**
 * 分片上传会话信息（持久化为 upload.json），合并时需要总分片数等信息。
 *
 * @param fileName 文件名
 * @param fileSize 文件字节数
 * @param totalChunks 分片总数
 * @param chunkSize 单个分片的字节数
 * @param uploaderId 上传用户标识
 */
public record UploadSession(String fileName, long fileSize, int totalChunks, long chunkSize,
                            Long uploaderId) {
}
