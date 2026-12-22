package com.gewu.infrastructure.security;

import com.gewu.module.auth.mapper.SysPermissionMapper;
import com.gewu.module.auth.mapper.SysUserRoleMapper;
import com.gewu.module.user.entity.User;
import com.gewu.module.user.mapper.UserMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;

/**
 * P1/arch-01 回归测试：RBAC 双轨（名单制 + DB 显式授予叠加，DB 失败降级）。
 *
 * <p>语义锚点（与实现注释一致）：
 * 名单命中 → ROLE_ADMIN；人人有 ROLE_USER；DB 授予叠加为增量入口；
 * DB 查询失败仅告警降级名单制结果，不阻断认证（可用性优先）。</p>
 */
@ExtendWith(MockitoExtension.class)
class CustomUserDetailsServiceRbacTest {

    @Mock
    private UserMapper userMapper;

    @Mock
    private SysUserRoleMapper sysUserRoleMapper;

    @Mock
    private SysPermissionMapper sysPermissionMapper;

    private CustomUserDetailsService service;

    @BeforeEach
    void setUp() {
        service = new CustomUserDetailsService(userMapper, sysUserRoleMapper, sysPermissionMapper);
    }

    private User user(long id, String username) {
        User u = new User();
        u.setId(id);
        u.setUsername(username);
        u.setPassword("encoded");
        u.setStatus(1);
        return u;
    }

    private List<String> authoritiesOf(UserDetails details) {
        return details.getAuthorities().stream().map(GrantedAuthority::getAuthority).sorted().toList();
    }

    @Test
    @DisplayName("名单管理员：ROLE_ADMIN + ROLE_USER")
    void adminAccountGetsAdminRole() {
        when(userMapper.findByUsername("admin")).thenReturn(user(1, "admin"));
        when(sysUserRoleMapper.selectRoleCodesByUserId(1L)).thenReturn(List.of());

        List<String> auth = authoritiesOf(service.loadUserByUsername("admin"));
        assertEquals(List.of("ROLE_ADMIN", "ROLE_USER"), auth);
    }

    @Test
    @DisplayName("普通用户：仅 ROLE_USER（无 DB 授予）")
    void normalUserGetsUserRoleOnly() {
        when(userMapper.findByUsername("alice")).thenReturn(user(2, "alice"));
        when(sysUserRoleMapper.selectRoleCodesByUserId(2L)).thenReturn(List.of());

        List<String> auth = authoritiesOf(service.loadUserByUsername("alice"));
        assertEquals(List.of("ROLE_USER"), auth);
    }

    @Test
    @DisplayName("普通用户叠加 DB 显式授予（含非内置角色）")
    void dbGrantIsStacked() {
        when(userMapper.findByUsername("bob")).thenReturn(user(3, "bob"));
        when(sysUserRoleMapper.selectRoleCodesByUserId(3L)).thenReturn(List.of("OPERATOR", "AUDITOR"));

        List<String> auth = authoritiesOf(service.loadUserByUsername("bob"));
        assertEquals(List.of("ROLE_AUDITOR", "ROLE_OPERATOR", "ROLE_USER"), auth);
    }

    @Test
    @DisplayName("DB 授予与内置角色重复时去重（LinkedHashSet 语义）")
    void duplicateGrantIsDeduplicated() {
        when(userMapper.findByUsername("admin")).thenReturn(user(1, "admin"));
        when(sysUserRoleMapper.selectRoleCodesByUserId(1L)).thenReturn(List.of("USER", "ADMIN"));

        List<String> auth = authoritiesOf(service.loadUserByUsername("admin"));
        assertEquals(List.of("ROLE_ADMIN", "ROLE_USER"), auth);
    }

    @Test
    @DisplayName("DB 查询失败降级名单制——不阻断认证（可用性优先）")
    void dbFailureFallsBackToWhitelist() {
        when(userMapper.findByUsername("admin")).thenReturn(user(1, "admin"));
        when(sysUserRoleMapper.selectRoleCodesByUserId(anyLong()))
                .thenThrow(new RuntimeException("db down"));

        UserDetails details = assertDoesNotThrow(() -> service.loadUserByUsername("admin"));
        assertEquals(List.of("ROLE_ADMIN", "ROLE_USER"), authoritiesOf(details));
    }

    @Test
    @DisplayName("DB 空白/脏 code 被过滤")
    void blankCodesAreSkipped() {
        when(userMapper.findByUsername("carol")).thenReturn(user(4, "carol"));
        when(sysUserRoleMapper.selectRoleCodesByUserId(4L)).thenReturn(java.util.Arrays.asList(" ", "", "OPS"));

        List<String> auth = authoritiesOf(service.loadUserByUsername("carol"));
        assertEquals(List.of("ROLE_OPS", "ROLE_USER"), auth);
    }

    @Test
    @DisplayName("用户不存在抛 UsernameNotFoundException")
    void unknownUserThrows() {
        when(userMapper.findByUsername("ghost")).thenReturn(null);
        assertThrows(UsernameNotFoundException.class, () -> service.loadUserByUsername("ghost"));
    }

    @Test
    @DisplayName("V2.22.0 R-B：ADMIN 授全部权限点（hasAuthority 消费）")
    void adminGetsAllPermissions() {
        when(userMapper.findByUsername("admin")).thenReturn(user(1, "admin"));
        when(sysUserRoleMapper.selectRoleCodesByUserId(1L)).thenReturn(List.of());
        when(sysPermissionMapper.selectAllCodes()).thenReturn(List.of("settings:manage", "trace:view"));

        List<String> auth = authoritiesOf(service.loadUserByUsername("admin"));
        assertEquals(List.of("ROLE_ADMIN", "ROLE_USER", "settings:manage", "trace:view"), auth);
    }

    @Test
    @DisplayName("V2.22.0 R-B：普通用户按「用户→角色→权限点」链路授点")
    void userGetsGrantedPermissions() {
        when(userMapper.findByUsername("alice")).thenReturn(user(2, "alice"));
        when(sysUserRoleMapper.selectRoleCodesByUserId(2L)).thenReturn(List.of("OPS"));
        when(sysPermissionMapper.selectCodesByUserId(2L)).thenReturn(List.of("evals:manage"));

        List<String> auth = authoritiesOf(service.loadUserByUsername("alice"));
        assertEquals(List.of("ROLE_OPS", "ROLE_USER", "evals:manage"), auth);
    }

    @Test
    @DisplayName("V2.22.0 R-B：权限点查询失败降级——仅角色授权，不阻断认证")
    void permissionDbFailureDegrades() {
        when(userMapper.findByUsername("alice")).thenReturn(user(2, "alice"));
        when(sysUserRoleMapper.selectRoleCodesByUserId(2L)).thenReturn(List.of());
        when(sysPermissionMapper.selectCodesByUserId(2L)).thenThrow(new RuntimeException("db down"));

        UserDetails details = assertDoesNotThrow(() -> service.loadUserByUsername("alice"));
        assertEquals(List.of("ROLE_USER"), authoritiesOf(details));
    }
}
