package com.gewu.module.plugin.controller;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import com.gewu.module.plugin.entity.PluginRegistry;
import com.gewu.module.plugin.service.PluginRegistryService;
import com.gewu.module.audit.service.AuditService;
import com.gewu.support.MethodSecurityTestConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.22.0 TB4：越权矩阵——插件仓库管理端点（@PreAuthorize settings:manage）。
 *
 * <p>@WebMvcTest + @EnableMethodSecurity 真实评估方法安全：权限点 → 200、
 * 缺权限点 → 403、匿名（默认安全链拒绝）→ 401。端点为纯管理面，无 owner 语义，
 * 故不设 owner/他人 两态（对齐 V2.17.6 路线的切片化变体）。</p>
 */
@WebMvcTest(
    controllers = PluginRegistryController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = jakarta.servlet.Filter.class)
)
@Import(MethodSecurityTestConfig.class)
class PluginRegistryControllerAuthzTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PluginRegistryService pluginRegistryService;

    @MockitoBean
    private AuditService auditService;

    @Test
    @DisplayName("持有 settings:manage：GET 列表 200")
    void adminAllowed() throws Exception {
        when(pluginRegistryService.list()).thenReturn(List.<PluginRegistry>of());
        doNothing().when(pluginRegistryService).ensureHealthProbeAsync();

        mockMvc.perform(get("/api/settings/plugins").with(user("admin").authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("settings:manage"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("登录但缺权限点：GET/POST 403")
    void normalUserForbidden() throws Exception {
        mockMvc.perform(get("/api/settings/plugins").with(user("user")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/settings/plugins/1/install").with(user("user")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("匿名：默认安全链 401")
    void anonymousUnauthorized() throws Exception {
        mockMvc.perform(get("/api/settings/plugins")).andExpect(status().isUnauthorized());
    }
}
