package com.gewu.module.knowledge.controller;

import com.gewu.common.GlobalExceptionHandler;
import com.gewu.module.knowledge.service.KnowledgeLibraryService;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.monitor.service.UsageQuotaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.17.6 越权矩阵第二批：知识库归属闸门（P0/sec-08）。
 *
 * <p>创建人放行 / ADMIN 放行 / 非创建人 403 / 不存在的库 404 / 未登录 403。</p>
 */
@ExtendWith(MockitoExtension.class)
class KnowledgeLibraryAuthzTest {

    @Mock
    private KnowledgeLibraryService libraryService;

    @Mock
    private UsageQuotaService usageQuotaService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new KnowledgeLibraryController(
                        libraryService, usageQuotaService,
                        mock(com.gewu.module.knowledge.service.KnowledgeLibraryAclService.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private void loginAs(String username) {
        if (username == null) {
            SecurityContextHolder.clearContext();
            return;
        }
        var auth = new UsernamePasswordAuthenticationToken(
                new User(username, "pwd", List.of(new SimpleGrantedAuthority("ROLE_USER"))),
                null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private com.gewu.module.knowledge.entity.KnowledgeLibrary lib(String id, String createdBy) {
        var l = new com.gewu.module.knowledge.entity.KnowledgeLibrary();
        l.setId(id);
        l.setCreatedBy(createdBy);
        return l;
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("DELETE /{id}：创建人放行")
    void deleteByCreatorAllowed() throws Exception {
        loginAs("alice");
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(false);
        when(libraryService.getById("kb-1")).thenReturn(lib("kb-1", "alice"));

        mockMvc.perform(delete("/api/knowledgeLibrary/kb-1")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("DELETE /{id}：ADMIN bypass 放行")
    void deleteByAdminAllowed() throws Exception {
        loginAs("bob");
        lenient().when(usageQuotaService.isCurrentUserAdmin()).thenReturn(true);
        // ADMIN 提前返回，不触达 getById——lenient 容忍未消费 stub
        lenient().when(libraryService.getById("kb-1")).thenReturn(lib("kb-1", "alice"));

        mockMvc.perform(delete("/api/knowledgeLibrary/kb-1")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("DELETE /{id}：非创建人 → 403")
    void deleteByNonCreatorForbidden() throws Exception {
        loginAs("mallory");
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(false);
        when(libraryService.getById("kb-1")).thenReturn(lib("kb-1", "alice"));

        mockMvc.perform(delete("/api/knowledgeLibrary/kb-1")).andExpect(status().isForbidden());
        verify(libraryService, never()).deleteLibrary(anyString());
    }

    @Test
    @DisplayName("PUT /{id}：非创建人 → 403")
    void updateByNonCreatorForbidden() throws Exception {
        loginAs("mallory");
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(false);
        when(libraryService.getById("kb-1")).thenReturn(lib("kb-1", "alice"));

        mockMvc.perform(put("/api/knowledgeLibrary/kb-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"改名\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("DELETE /{id}：库不存在 → 404")
    void deleteMissingLibrary404() throws Exception {
        loginAs("alice");
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(false);
        when(libraryService.getById("kb-x")).thenReturn(null);

        mockMvc.perform(delete("/api/knowledgeLibrary/kb-x")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("DELETE /{id}：未登录（无 Authentication）→ 403")
    void deleteAnonymousForbidden() throws Exception {
        loginAs(null);
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(false);
        when(libraryService.getById("kb-1")).thenReturn(lib("kb-1", "alice"));

        mockMvc.perform(delete("/api/knowledgeLibrary/kb-1")).andExpect(status().isForbidden());
    }
}
