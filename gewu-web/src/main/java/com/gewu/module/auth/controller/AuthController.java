package com.gewu.module.auth.controller;

import com.gewu.common.ErrorCode;
import com.gewu.common.BizException;
import com.gewu.common.R;
import com.gewu.module.auth.dto.*;
import com.gewu.module.user.entity.User;
import com.gewu.module.auth.service.SysTokenService;
import com.gewu.module.user.dto.UserInfoView;
import com.gewu.module.user.service.UserService;
import com.gewu.infrastructure.security.AdminAccounts;
import com.gewu.infrastructure.security.AuthThrottleService;
import com.gewu.security.JwtUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

/**
 * 认证控制器
 * 提供登录、注册等认证相关接口
 */
@Slf4j
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final UserService userService;
    private final AuthenticationManager authenticationManager;
    private final JwtUtil jwtUtil;
    private final SysTokenService sysTokenService;
    private final AuthThrottleService authThrottleService;
    /** P1/mid-05：统一 IP 解析（XFF 可信代理门控，防伪造绕过登录限流） */
    private final com.gewu.infrastructure.security.ClientIpResolver clientIpResolver;
    /** V2.22.0 R-B TB3：accessCodes 透出（前端统一权限判断） */
    private final com.gewu.module.auth.service.PermissionService permissionService;
    private final com.gewu.module.auth.service.TenantModuleService tenantModuleService;

    /**
     * 用户登录
     */
    @PostMapping("/login")
    public R<LoginResponse> login(@Valid @RequestBody LoginRequest loginRequest,
                                     HttpServletRequest httpRequest) {
        // 登录限流：按 用户名|IP 维度防暴力破解（5 次/300 秒）
        String throttleKey = loginRequest.getUsername() + "|" + getClientIp(httpRequest);
        if (!authThrottleService.isAllowed(throttleKey)) {
            log.warn("登录尝试过于频繁，已限流: key={}", throttleKey);
            throw new BizException(
                    ErrorCode.API_RATE_LIMIT.getCode(),
                    "登录尝试过于频繁，请稍后再试"
            );
        }

        // 验证用户凭据
        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            loginRequest.getUsername(),
                            loginRequest.getPassword()
                    )
            );
        } catch (BadCredentialsException e) {
            // 登录失败计入限流窗口
            authThrottleService.recordFailure(throttleKey);
            throw new BizException(
                    ErrorCode.UNAUTHORIZED.getCode(),
                    "用户名或密码错误"
            );
        }

        // 登录成功，重置限流计数
        authThrottleService.reset(throttleKey);

        SecurityContextHolder.getContext().setAuthentication(authentication);

        // 生成JWT令牌
        String token = jwtUtil.generateToken(loginRequest.getUsername());
        String refreshToken = jwtUtil.generateRefreshToken(loginRequest.getUsername());

        // 更新最后登录时间
        User user = userService.findByUsername(loginRequest.getUsername());
        if (user != null) {
            userService.updateLastLoginTime(user.getId());
            // 保存 token 到数据库（替代 Redis）
            String deviceInfo = httpRequest.getHeader("User-Agent");
            String ipAddress = getClientIp(httpRequest);
            // P19：设备标识优先取客户端 deviceId；缺省时以 UA 派生稳定键（兼容旧客户端）
            String deviceId = loginRequest.getDeviceId();
            if (deviceId == null || deviceId.isBlank()) {
                deviceId = "ua-" + Integer.toHexString((deviceInfo == null ? "" : deviceInfo).hashCode());
            }
            sysTokenService.saveToken(user.getId(), token, refreshToken, deviceInfo, ipAddress,
                    deviceId);
        }

        log.info("用户登录成功: {}", loginRequest.getUsername());
        return R.success("登录成功", buildLoginResponse(token, refreshToken, user));
    }

    /**
     * 获取客户端真实 IP。P1/mid-05：统一收敛到 ClientIpResolver
     * （trust-forwarded-for 门控——直连部署不受 X-Forwarded-For 伪造影响）
     */
    private String getClientIp(HttpServletRequest request) {
        return clientIpResolver.resolve(request);
    }

    /**
     * 用户注册
     */
    @PostMapping("/register")
    public R<LoginResponse> register(@Valid @RequestBody RegisterRequest registerRequest,
                                        HttpServletRequest httpRequest) {
        // P0/sec-09：注册密码强度校验（与改密同策略：≥8 位且含字母与数字）
        validatePasswordStrength(registerRequest.getPassword());
        // 注册用户
        User user = userService.register(
                registerRequest.getUsername(),
                registerRequest.getEmail(),
                registerRequest.getPassword()
        );

        // 注册成功后自动登录
        String token = jwtUtil.generateToken(registerRequest.getUsername());
        String refreshToken = jwtUtil.generateRefreshToken(registerRequest.getUsername());

        // 保存 token 到数据库
        String deviceInfo = httpRequest.getHeader("User-Agent");
        String ipAddress = getClientIp(httpRequest);
        // P19：注册流程优先用客户端 deviceId；缺省以 UA 派生稳定设备键
        String deviceId = registerRequest.getDeviceId();
        if (deviceId == null || deviceId.isBlank()) {
            deviceId = "ua-" + Integer.toHexString((deviceInfo == null ? "" : deviceInfo).hashCode());
        }
        sysTokenService.saveToken(user.getId(), token, refreshToken, deviceInfo, ipAddress, deviceId);

        log.info("用户注册成功: {}", registerRequest.getUsername());
        return R.success("注册成功", buildLoginResponse(token, refreshToken, user));
    }

    /**
     * 刷新令牌。
     * P0/sec-04 加固：refresh 必须是 refresh 类型 JWT（typ claim）+ DB 行有效（status=1 且未过
     * refreshExpiresAt）——access token 不可冒充 refresh 续期，已登出/已失效行的 refresh 不可再用。
     */
    @PostMapping("/refresh")
    public R<RefreshTokenResponse> refreshToken(@Valid @RequestBody RefreshTokenRequest refreshTokenRequest) {
        String refreshToken = refreshTokenRequest.getRefreshToken();
        String username;
        try {
            username = jwtUtil.getUsernameFromToken(refreshToken);
        } catch (Exception e) {
            throw new BizException(ErrorCode.UNAUTHORIZED.getCode(), "刷新令牌失败：无效的刷新令牌");
        }
        User user = userService.findByUsername(username);

        boolean jwtValid = user != null
                && jwtUtil.validateToken(refreshToken, username, JwtUtil.TOKEN_TYPE_REFRESH);
        boolean dbValid = jwtValid && sysTokenService.isRefreshTokenValid(refreshToken);

        if (dbValid) {
            // P19：刷新前反查原设备标识，新 token 保持同设备归属
            String deviceId = sysTokenService.findDeviceIdByRefreshToken(refreshToken);
            // 使旧 refresh token 失效
            sysTokenService.invalidateRefreshToken(refreshToken);
            // 生成新 token 并保存
            String newToken = jwtUtil.generateToken(username);
            String newRefreshToken = jwtUtil.generateRefreshToken(username);
            sysTokenService.saveToken(user.getId(), newToken, newRefreshToken, null, null, deviceId);

            return R.success(RefreshTokenResponse.builder()
                    .token(newToken)
                    .refreshToken(newRefreshToken)
                    .build());
        }

        throw new BizException(
                ErrorCode.UNAUTHORIZED.getCode(),
                "刷新令牌失败：无效的刷新令牌"
        );
    }

    /**
     * 获取当前用户信息
     */
    @GetMapping("/me")
    public R<UserInfoView> getCurrentUser(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new BizException(
                    ErrorCode.UNAUTHORIZED.getCode(),
                    "未认证"
            );
        }

        String username = authentication.getName();
        User user = userService.findByUsername(username);

        if (user == null) {
            throw new BizException(
                    ErrorCode.NOT_FOUND.getCode(),
                    "用户不存在"
            );
        }

        return R.success(buildUserInfo(user));
    }

    /**
     * 用户登出
     * 使当前 token 失效（数据库标记 status=0）；invalidateToken 内部已同时失效同行的
     * refresh token（P0/sec-04）
     */
    @PostMapping("/logout")
    public R<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization) {
        if (authorization != null && authorization.startsWith("Bearer ")) {
            String token = authorization.substring(7);
            sysTokenService.invalidateToken(token);
        }
        return R.success("登出成功", null);
    }

    /**
     * P0/sec-09：注册密码强度——长度 ≥8 且同时含字母与数字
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
     * 构建登录响应
     */
    private LoginResponse buildLoginResponse(String token, String refreshToken, User user) {
        return LoginResponse.builder()
                .token(token)
                .refreshToken(refreshToken)
                .user(buildUserInfo(user))
                .build();
    }

    /**
     * 构建用户信息 DTO
     */
    private UserInfoView buildUserInfo(User user) {
        if (user == null) {
            return null;
        }
        return UserInfoView.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .nickname(user.getNickname())
                .avatar(user.getAvatar())
                .status(user.getStatus())
                .createTime(user.getCreateTime())
                .updateTime(user.getUpdateTime())
                .admin(AdminAccounts.isAdmin(user.getUsername()))
                .accessCodes(permissionService.accessCodesFor(user.getId(), user.getUsername(), user.getTenantId()))
                .tenantModules(tenantModuleService.enabledModuleCodes(
                        user.getTenantId() != null ? user.getTenantId() : 1L).stream().sorted().toList())
                .mustChangePassword(Boolean.TRUE.equals(user.getMustChangePassword()))
                .tenantId(user.getTenantId())
                .build();
    }
}
