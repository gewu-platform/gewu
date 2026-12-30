package com.gewu.module.user.controller;

import com.gewu.common.ErrorCode;
import com.gewu.common.BizException;
import com.gewu.common.R;
import com.gewu.module.user.entity.User;
import com.gewu.module.user.dto.UserInfoView;
import com.gewu.module.user.service.UserService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;

/**
 * 用户控制器
 * 提供用户相关的接口
 */
@Slf4j
@RestController
@RequestMapping("/api/user")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final PasswordEncoder passwordEncoder;
    /** P0/sec-09：改密后失效全部 token */
    private final com.gewu.module.auth.service.SysTokenService sysTokenService;
    /** V2.21.0/C2.2：密码变更审计 */
    private final com.gewu.module.audit.service.AuditService auditService;
    /** V2.22.0 R-B TB3：accessCodes 透出 */
    private final com.gewu.module.auth.service.PermissionService permissionService;
    private final com.gewu.module.auth.service.TenantModuleService tenantModuleService;

    /**
     * 获取当前用户信息
     */
    @GetMapping("/profile")
    public R<UserInfoView> getCurrentUser(Authentication authentication) {
        String username = resolveUsername(authentication);
        User user = userService.findByUsername(username);
        if (user == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "用户不存在");
        }
        return R.success(buildUserInfo(user));
    }

    /**
     * 更新用户信息
     */
    @PutMapping("/profile")
    public R<UserInfoView> updateUserProfile(
            @RequestBody UserUpdateRequest request,
            Authentication authentication) {

        String username = resolveUsername(authentication);
        User existingUser = userService.findByUsername(username);
        if (existingUser == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "用户不存在");
        }

        if (request.getNickname() != null) {
            existingUser.setNickname(request.getNickname());
        }
        if (request.getAvatar() != null) {
            existingUser.setAvatar(request.getAvatar());
        }
        existingUser.setUpdateTime(LocalDateTime.now());
        userService.updateById(existingUser);

        log.info("用户信息更新成功: {}", username);
        return R.success("用户信息更新成功", buildUserInfo(existingUser));
    }

    /**
     * 更改密码。
     * P0/sec-09 加固：改密成功后失效该用户全部 token（全端下线，对齐 ARCHITECTURE.md 安全模型声明）；
     * 新密码强度校验（≥8 位且含字母与数字）。
     */
    @PutMapping("/password")
    public R<Void> changePassword(
            @RequestBody ChangePasswordRequest request,
            Authentication authentication) {

        String username = resolveUsername(authentication);
        User user = userService.findByUsername(username);
        if (user == null) {
            throw new BizException(ErrorCode.NOT_FOUND.getCode(), "用户不存在");
        }

        // 验证原密码
        if (request.getOldPassword() == null || !passwordEncoder.matches(request.getOldPassword(), user.getPassword())) {
            throw new BizException(ErrorCode.UNAUTHORIZED.getCode(), "原密码不正确");
        }

        // P0/sec-09：密码强度校验
        validatePasswordStrength(request.getNewPassword());

        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        user.setUpdateTime(LocalDateTime.now());
        userService.updateById(user);

        // P0/sec-09：全端下线——已泄露的旧 token 改密后立即失效
        sysTokenService.invalidateAllByUserId(user.getId());
        // V3.0.0 R2 T2.5：改密后清除首登标记
        user.setMustChangePassword(false);
        userService.updateById(user);

        // V2.21.0/C2.2：密码变更补审计（敏感凭证变更留痕；detail 不含任何密码值）
        auditService.record("user.password_change", "sys_user", String.valueOf(user.getId()),
                java.util.Map.of("username", username, "tokensInvalidated", "all"), true);

        log.info("用户密码更改成功(全部 token 已失效): {}", username);
        return R.success("密码更改成功，所有设备已退出登录，请重新登录", null);
    }

    /**
     * P0/sec-09：密码强度——长度 ≥8 且同时含字母与数字
     */
    private void validatePasswordStrength(String password) {
        if (password == null || password.length() < 8) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "密码长度至少 8 位");
        }
        boolean hasLetter = password.chars().anyMatch(Character::isLetter);
        boolean hasDigit = password.chars().anyMatch(Character::isDigit);
        if (!hasLetter || !hasDigit) {
            throw new BizException(ErrorCode.BAD_REQUEST.getCode(), "密码需同时包含字母和数字");
        }
    }

    /**
     * 解析认证用户名
     */
    private String resolveUsername(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || "anonymousUser".equals(authentication.getName())) {
            throw new BizException(ErrorCode.UNAUTHORIZED.getCode(), "未认证");
        }
        return authentication.getName();
    }

    /**
     * 构建用户信息 DTO
     */
    private UserInfoView buildUserInfo(User user) {
        return UserInfoView.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .nickname(user.getNickname())
                .avatar(user.getAvatar())
                .status(user.getStatus())
                .createTime(user.getCreateTime())
                .updateTime(user.getUpdateTime())
                .accessCodes(permissionService.accessCodesFor(user.getId(), user.getUsername(), user.getTenantId()))
                .tenantModules(tenantModuleService.enabledModuleCodes(
                        user.getTenantId() != null ? user.getTenantId() : 1L).stream().sorted().toList())
                .build();
    }

    /**
     * 用户信息更新请求
     */
    @Data
    public static class UserUpdateRequest {
        private String nickname;
        private String avatar;
    }

    /**
     * 密码更改请求
     */
    @Data
    public static class ChangePasswordRequest {
        private String oldPassword;
        private String newPassword;
    }
}
