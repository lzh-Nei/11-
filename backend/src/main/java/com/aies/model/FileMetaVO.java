package com.aies.model;

/**
 * 文件中心列表项：在文件元数据之上补上传者姓名与班级，供管理端/教师端展示。
 *
 * @param id ID
 * @param name 名称
 * @param size 大小
 * @param uploadTime 上传时间
 * @param uploaderId 上传者 ID
 * @param uploaderName 上传者姓名
 * @param className 班级名称
 */
public record FileMetaVO(String id, String name, long size, String uploadTime,
                         Long uploaderId, String uploaderName, String className) {
}
