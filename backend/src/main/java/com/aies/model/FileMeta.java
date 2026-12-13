package com.aies.model;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 已入库文件的元数据（同时用作服务端持久化 JSON 与 API 响应）。
 *
 * @param id ID
 * @param name 名称
 * @param size 大小
 * @param md5 MD5 摘要
 * @param uploadTime 上传时间
 * @param uploaderId 上传者 ID
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FileMeta(String id, String name, long size, String md5, String uploadTime,
                       Long uploaderId) {
}
