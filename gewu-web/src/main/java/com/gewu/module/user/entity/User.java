package com.gewu.module.user.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 用户实体
 * 存储系统用户的基本信息
 */
@Data
@TableName("sys_user")
public class User implements Serializable {
    private static final long serialVersionUID = 1L;

    /**
     * 用户ID
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 用户名
     */
    private String username;

    /**
     * 邮箱
     */
    private String email;

    /**
     * 密码（BCrypt 加密存储）
     */
    private String password;

    /**
     * 用户昵称
     */
    private String nickname;
    /** V3.0.0 R10/TR2：主体类型 human / bot（Bot 独立主体，并入用户体系） */
    private String userType;

    /**
     * 头像URL
     */
    private String avatar;

    /**
     * 用户状态：0-禁用，1-启用
     */
    private Integer status;

    /**
     * 是否删除：0-未删除，1-已删除
     */
    private Integer deleted;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

    /**
     * 最后登录时间
     */
    private LocalDateTime lastLoginTime;

    /**
     * V3.0.0 R2 T2.5：首次登录强制改密（默认管理员初始凭据标记 true；改密后清除）
     */
    private Boolean mustChangePassword;

    /**
     * V3.0.0 R2 T2.1：归属租户（隔离判定以库内查询为准，JWT 仅作身份）
     */
    private Long tenantId;
}
