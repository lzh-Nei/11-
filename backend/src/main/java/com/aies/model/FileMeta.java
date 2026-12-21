package com.aies.model;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 已入库文件的元数据（同时用作服务端持久化 JSON 与 API 响应）。
 *
 * @param id 文件标识
 * @param name 文件名
 * @param size 字节数
 * @param md5 内容校验值
 * @param uploadTime 上传时间
 * @param uploaderId 上传用户标识
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FileMeta(String id, String name, long size, String md5, String uploadTime,
                       Long uploaderId) {
}
