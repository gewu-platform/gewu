package com.gewu.module.user.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 用户信息 DTO
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserInfoView {

    private Long id;

    private String username;

    private String email;

    private String nickname;

    private String avatar;

    private Integer status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    /** P8b 权限管控：是否管理员（Agent 管理/审批可见性用） */
    private Boolean admin;

    /** V2.22.0 R-B：权限点集合（accessCodes，前端统一权限判断用；ADMIN = 全部） */
    private java.util.List<String> accessCodes;

    /** V3.0.0 R2 T2.5：首登强制改密标记（前端据此弹出改密弹窗） */
    private Boolean mustChangePassword;

    /** V3.0.0 R2 T2.1：归属租户 id（隔离判定以库内查询为准，此字段仅展示） */
    private Long tenantId;

    /** V3.0.0 R4.6：本租户已开通菜单模块 code 集（前端导航过滤；空集=未启用模块治理） */
    private java.util.List<String> tenantModules;
}
