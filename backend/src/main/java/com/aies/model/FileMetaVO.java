package com.aies.model;

/**
 * 文件中心列表项：在文件元数据之上补上传者姓名与班级，供管理端/教师端展示。
 *
 * @param id 文件标识
 * @param name 文件名
 * @param size 字节数
 * @param uploadTime 上传时间
 * @param uploaderId 上传用户标识
 * @param uploaderName 上传人姓名
 * @param className 所属班级
 * @param submissionId 作业提交标识，独立上传文件为空
 */
public record FileMetaVO(String id, String name, long size, String uploadTime,
                         Long uploaderId, String uploaderName, String className, Long submissionId) {
}
