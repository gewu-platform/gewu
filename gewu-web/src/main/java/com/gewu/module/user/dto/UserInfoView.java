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
}
