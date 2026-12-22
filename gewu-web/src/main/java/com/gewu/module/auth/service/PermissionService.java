package com.gewu.module.auth.service;

import com.gewu.infrastructure.security.AdminAccounts;
import com.gewu.module.auth.mapper.SysPermissionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 权限点查询服务（V2.22.0 R-B TB3：accessCodes 透出）。
 *
 * <p>供 /api/auth/me 与登录响应填充 {@code accessCodes}（前端 R-C2 统一权限判断用）。
 * ADMIN（名单制或 DB ADMIN 角色）返回全部权限点；其余按「用户→角色→权限点」链路。
 * 查询失败返回空列表（不阻断登录/信息接口）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PermissionService {

    private final SysPermissionMapper sysPermissionMapper;

    /** 用户的权限点集合（ADMIN 返回全部；失败返回空列表） */
    public List<String> accessCodesFor(Long userId, String username) {
        try {
            boolean admin = AdminAccounts.isAdmin(username);
            List<String> codes = admin
                    ? sysPermissionMapper.selectAllCodes()
                    : sysPermissionMapper.selectCodesByUserId(userId);
            return codes == null ? List.of() : codes;
        } catch (Exception e) {
            log.warn("[R-B] 查询权限点失败（降级空集）：userId={}, err={}", userId, e.getMessage());
            return List.of();
        }
    }

    /** 全部已注册权限点 key（启动自检用） */
    public List<String> allCodes() {
        return sysPermissionMapper.selectAllCodes();
    }
}
