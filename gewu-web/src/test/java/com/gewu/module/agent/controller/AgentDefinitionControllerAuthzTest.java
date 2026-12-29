package com.gewu.module.agent.controller;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import com.gewu.module.agent.definition.AgentDefinition;
import com.gewu.module.agent.registry.AgentRegistry;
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
 * V2.22.0 TB4：越权矩阵——Agent 定义管理端点（@PreAuthorize agent:definitions:manage）。
 * 三态：权限点 → 200 / 缺权限点 → 403 / 匿名 → 401。纯管理面，无 owner 语义。
 */
@WebMvcTest(
    controllers = AgentDefinitionController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = jakarta.servlet.Filter.class)
)
@Import(MethodSecurityTestConfig.class)
class AgentDefinitionControllerAuthzTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AgentRegistry agentRegistry;

    @MockitoBean
    private AuditService auditService;

    @MockitoBean
    private com.gewu.module.workflow.service.DefinitionVersionService versionService;

    @Test
    @DisplayName("持有 agent:definitions:manage：GET 定义列表 200")
    void adminAllowed() throws Exception {
        when(agentRegistry.listAll()).thenReturn(List.<AgentDefinition>of());

        mockMvc.perform(get("/api/agent/definitions").with(user("admin").authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("agent:definitions:manage"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("登录但缺权限点：GET/POST 403")
    void normalUserForbidden() throws Exception {
        mockMvc.perform(get("/api/agent/definitions").with(user("user")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/agent/definitions").with(user("user")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("匿名：默认安全链 401")
    void anonymousUnauthorized() throws Exception {
        mockMvc.perform(get("/api/agent/definitions")).andExpect(status().isUnauthorized());
    }
}
