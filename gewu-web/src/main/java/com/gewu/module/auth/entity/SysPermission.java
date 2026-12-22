package com.gewu.module.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 权限点实体（V2.22.0 R-B，arch-01 第二步）。
 *
 * <p>权限点为「动词:资源」扁平 key（如 {@code settings:manage}），
 * {@code @PreAuthorize("hasAuthority('key')")} 消费；{@code urlPattern} 仅说明性，
 * 不做运行时路由匹配（URL 前缀仍由 SecurityConfig 兜底）。</p>
 */
@Data
@TableName("sys_permission")
public class SysPermission {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 权限点 key（@PreAuthorize hasAuthority 消费） */
    private String code;

    /** 展示名 */
    private String name;

    /** 说明性 URL 模式（如 /api/settings/**） */
    private String urlPattern;

    private String description;

    private LocalDateTime createTime;
}
