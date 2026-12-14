package com.gewu.module.auth.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.auth.entity.SysUserRole;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 用户-角色关联 Mapper（P1/arch-01 第一步）
 */
@Mapper
public interface SysUserRoleMapper extends BaseMapper<SysUserRole> {

    /** 查询用户被授予的角色编码（join sys_role 取 code） */
    List<String> selectRoleCodesByUserId(@Param("userId") Long userId);
}
