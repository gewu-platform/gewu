package com.gewu.module.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.auth.entity.SysPermission;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 权限点 Mapper（V2.22.0 R-B）：权限点注册表 + 用户维度权限点查询。
 */
@Mapper
public interface SysPermissionMapper extends BaseMapper<SysPermission> {

    /** 全部注册权限点 key（启动自检与 ADMIN 全量授予用） */
    List<String> selectAllCodes();

    /** 查询用户经「用户→角色→角色-权限点」链路获得的权限点 key 集合 */
    List<String> selectCodesByUserId(@Param("userId") Long userId);
}
