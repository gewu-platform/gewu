package com.gewu.module.agent.controller;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import com.gewu.module.agent.skill.SkillLibraryService;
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
 * V2.22.0 TB4：越权矩阵——公共 Skill 库端点（@PreAuthorize settings:manage）。
 * 三态：权限点 → 200 / 缺权限点 → 403 / 匿名 → 401。纯管理面，无 owner 语义。
 */
@WebMvcTest(
    controllers = SkillLibraryController.class,
    excludeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = jakarta.servlet.Filter.class)
)
@Import(MethodSecurityTestConfig.class)
class SkillLibraryControllerAuthzTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SkillLibraryService skillLibrary;

    @Test
    @DisplayName("持有 settings:manage：GET Skill 清单 200")
    void adminAllowed() throws Exception {
        when(skillLibrary.list()).thenReturn(List.of());

        mockMvc.perform(get("/api/settings/skills").with(user("admin").authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("settings:manage"))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("登录但缺权限点：GET/POST 403")
    void normalUserForbidden() throws Exception {
        mockMvc.perform(get("/api/settings/skills").with(user("user")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/settings/skills/rescan").with(user("user")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("匿名：默认安全链 401")
    void anonymousUnauthorized() throws Exception {
        mockMvc.perform(get("/api/settings/skills")).andExpect(status().isUnauthorized());
    }
}
