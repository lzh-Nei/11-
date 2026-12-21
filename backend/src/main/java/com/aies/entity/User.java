package com.aies.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import com.aies.security.ContactCipher;

import java.time.LocalDateTime;

/**
 * 系统用户（03-数据库设计 §3.1 五表RBAC标准）。
 *
 * <p>对应表 sys_user；password 字段保存的是 BCrypt 密文，不是明文。
 * 角色不再落在用户表上，经 sys_user_role 关联 sys_role（见 {@link SysRole}）。</p>
 */
@Data
@TableName("sys_user")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 登录账号（学号/工号），唯一 */
    private String username;

    /** BCrypt 密码密文，长度 60 */
    private String password;

    /** 姓名（PII，日志脱敏） */
    private String realName;

    /** 联系手机号（PII，展示脱敏） */
    private String phone;

    /** 邮箱，邮箱码登录/找回前置 */
    private String email;

    public void setEmail(String value) {
        email = ContactCipher.decode("email", value);
    }

    public void setPhone(String value) {
        phone = ContactCipher.decode("phone", value);
    }

    /** 仅在同步插入时转换字段，保留 MyBatis 回填的主键。 */
    public void insertWithProtectedContacts(java.util.function.Consumer<User> insert) {
        String rawEmail = email;
        String rawPhone = phone;
        try {
            email = ContactCipher.encode("email", rawEmail);
            phone = ContactCipher.encode("phone", rawPhone);
            insert.accept(this);
        } finally {
            email = rawEmail;
            phone = rawPhone;
        }
    }

    /** 学生所属班级，外键在 V2 迁移补加 */
    private Long classId;

    /** 1 正常，0 禁用（禁用→40103） */
    private Integer status;

    /** 1 首登强制改密，0 否 */
    private Integer firstLogin;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
