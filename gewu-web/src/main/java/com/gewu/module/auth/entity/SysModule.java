package com.gewu.module.auth.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 模块目录（V3.0.0 R4.6）：菜单模块注册表——租户开通与菜单可见性的数据源。
 */
@Data
@TableName("sys_module")
public class SysModule implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private String code;

    private String name;

    /** 1=平台专属（租户不可自行开通） */
    private Integer platformOnly;

    /** 1=租户创建默认开通 */
    private Integer defaultEnabled;

    /** 模块聚合的权限点 code（逗号分隔；空=纯前端导航模块） */
    private String permissionCodes;

    private Integer sort;

    private LocalDateTime createTime;
}
