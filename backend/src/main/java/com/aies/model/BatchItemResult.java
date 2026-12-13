package com.aies.model;

/**
 * 批量上传中单个文件的结果（互不影响，逐个返回成败）。
 *
 * @param fileName 文件名
 * @param ok 是否成功
 * @param fileId 文件 ID
 * @param message 消息内容
 */
public record BatchItemResult(String fileName, boolean ok, String fileId, String message) {
}
