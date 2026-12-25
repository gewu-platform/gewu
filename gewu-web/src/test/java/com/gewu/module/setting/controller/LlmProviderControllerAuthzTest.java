package com.gewu.module.setting.controller;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import com.gewu.module.setting.service.LlmProviderService;
import com.gewu.module.setting.service.ProviderConnectivityService;
import com.gewu.module.audit.service.AuditService;
import com.gewu.support.MethodSecurityTestConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.22.0 TB4：越权矩阵——模型服务配置端点（@PreAuthorize settings:manage）。
 * 三态：权限点 → 200 / 缺权限点 → 403 / 匿名 → 401。纯管理面，无 owner 语义。
 */
@WebMvcTest(
    controllers = LlmProviderController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = jakarta.servlet.Filter.class)
)
@Import(MethodSecurityTestConfig.class)
class LlmProviderControllerAuthzTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private LlmProviderService llmProviderService;

    @MockitoBean
    private ProviderConnectivityService connectivityService;

    @MockitoBean
    private com.gewu.module.setting.service.ModelCatalogService catalogService;

    @MockitoBean
    private AuditService auditService;

    @Test
    @DisplayName("持有 settings:manage：GET Provider 列表 200")
    void adminAllowed() throws Exception {
        when(llmProviderService.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/settings/providers").with(user("admin").authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("settings:manage"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("登录但缺权限点：GET/POST 403")
    void normalUserForbidden() throws Exception {
        mockMvc.perform(get("/api/settings/providers").with(user("user")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/settings/providers").with(user("user")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("匿名：默认安全链 401")
    void anonymousUnauthorized() throws Exception {
        mockMvc.perform(get("/api/settings/providers")).andExpect(status().isUnauthorized());
    }
}
