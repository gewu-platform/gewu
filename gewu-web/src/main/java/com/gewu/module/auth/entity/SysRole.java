package com.gewu.module.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 角色实体（P1/arch-01 第一步）
 *
 * <p>code 唯一；Spring Security 角色名 = {@code ROLE_ + code}。
 * 与 {@link com.gewu.infrastructure.security.AdminAccounts} 名单双轨：
 * 名单命中授 ROLE_ADMIN（存量行为不变），本表显式授予叠加（多角色扩展入口）。</p>
 */
@Data
@TableName("sys_role")
public class SysRole {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 角色编码（ADMIN/USER/...），映射 ROLE_{code} */
    private String code;

    /** 展示名 */
    private String name;

    private String description;

    /** V3.0.0 R4.5：归属租户（NULL=平台内置共享角色） */
    private Long tenantId;

    private LocalDateTime createTime;
}
