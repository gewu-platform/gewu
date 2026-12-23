package com.gewu.module.agent.controller;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import com.gewu.module.agent.service.AgentService;
import com.gewu.module.agent.tools.ToolRegistry;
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
 * V2.22.0 TB4：越权矩阵——Agent 工具审批端点（@PreAuthorize agent:approval:manage）。
 * 三态：权限点 → 200 / 缺权限点 → 403 / 匿名 → 401。纯管理面，无 owner 语义。
 */
@WebMvcTest(
    controllers = AgentToolController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = jakarta.servlet.Filter.class)
)
@Import(MethodSecurityTestConfig.class)
class AgentToolControllerAuthzTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AgentService agentService;

    @MockitoBean
    private ToolRegistry toolRegistry;

    @Test
    @DisplayName("持有 agent:approval:manage：GET /tools 200")
    void adminAllowed() throws Exception {
        when(agentService.getTools()).thenReturn(List.of());

        mockMvc.perform(get("/api/agent/tools").with(user("admin").authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("agent:approval:manage"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("登录但缺权限点：GET /tools 200（对话页共用，无 @PreAuthorize）；审批端点 403")
    void normalUserForbidden() throws Exception {
        // /api/agent/tools 无 @PreAuthorize（前端对话页加载工具清单用），登录即可访问
        mockMvc.perform(get("/api/agent/tools").with(user("user")))
                .andExpect(status().isOk());
        // 审批三端点才挂 agent:approval:manage
        mockMvc.perform(post("/api/agent/approval/approve").with(user("user")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/agent/approval/reject").with(user("user")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/agent/approval/pending").with(user("user")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("匿名：默认安全链 401")
    void anonymousUnauthorized() throws Exception {
        mockMvc.perform(get("/api/agent/tools")).andExpect(status().isUnauthorized());
    }
}
