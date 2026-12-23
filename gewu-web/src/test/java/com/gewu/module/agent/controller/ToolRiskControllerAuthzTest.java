package com.gewu.module.agent.controller;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import com.gewu.module.agent.tools.SandboxPolicy;
import com.gewu.module.agent.tools.ToolRegistry;
import com.gewu.module.audit.service.AuditService;
import com.gewu.support.MethodSecurityTestConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.22.0 TB4：越权矩阵——工具风险级端点（@PreAuthorize settings:manage）。
 * 三态：权限点 → 200 / 缺权限点 → 403 / 匿名 → 401。纯管理面，无 owner 语义。
 * GET 允许字段为 null（LinkedHashMap 接受 null 值），无需 stub 服务。
 */
@WebMvcTest(
    controllers = ToolRiskController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = jakarta.servlet.Filter.class)
)
@Import(MethodSecurityTestConfig.class)
class ToolRiskControllerAuthzTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ToolRegistry toolRegistry;

    @MockitoBean
    private SandboxPolicy sandboxPolicy;

    @MockitoBean
    private AuditService auditService;

    @Test
    @DisplayName("持有 settings:manage：GET 风险清单 200")
    void adminAllowed() throws Exception {
        mockMvc.perform(get("/api/settings/tool-risks").with(user("admin").authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("settings:manage"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("登录但缺权限点：GET/POST 403")
    void normalUserForbidden() throws Exception {
        mockMvc.perform(get("/api/settings/tool-risks").with(user("user")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/settings/tool-risks/some-tool").with(user("user")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("匿名：默认安全链 401")
    void anonymousUnauthorized() throws Exception {
        mockMvc.perform(get("/api/settings/tool-risks")).andExpect(status().isUnauthorized());
    }
}
