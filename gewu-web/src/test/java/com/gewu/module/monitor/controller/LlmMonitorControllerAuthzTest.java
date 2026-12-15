package com.gewu.module.monitor.controller;

import com.gewu.common.GlobalExceptionHandler;
import com.gewu.module.monitor.dto.CallLogQuery;
import com.gewu.module.monitor.service.LlmMonitorService;
import com.gewu.module.monitor.service.UsageQuotaService;
import com.gewu.module.monitor.service.UsageReportService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.17.3 第二批 #4：越权矩阵——监控端点权限（P0/sec-07 + P1/mid-06）。
 *
 * <p>standalone MockMvc + mock 服务层 + GlobalExceptionHandler（真实 403 映射）：
 * 覆盖 /stats、/models、/logs、/usage/report 四端点的 ADMIN/普通用户/匿名三态。</p>
 */
@ExtendWith(MockitoExtension.class)
class LlmMonitorControllerAuthzTest {

    @Mock
    private LlmMonitorService llmMonitorService;

    @Mock
    private UsageReportService usageReportService;

    @Mock
    private UsageQuotaService usageQuotaService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new LlmMonitorController(
                        llmMonitorService, usageReportService, usageQuotaService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private void asAdmin(boolean admin, Long userId) {
        lenient().when(usageQuotaService.isCurrentUserAdmin()).thenReturn(admin);
        lenient().when(usageQuotaService.resolveCurrentUserId()).thenReturn(userId);
    }

    private com.baomidou.mybatisplus.extension.plugins.pagination.Page stubPage() {
        return new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(1, 10); // 空页，无记录
    }

    @Test
    @DisplayName("ADMIN：/stats、/models、/usage/report?view=user 全放行")
    void adminAllowed() throws Exception {
        asAdmin(true, 1L);
        mockMvc.perform(get("/api/monitor/stats")).andExpect(status().isOk());
        mockMvc.perform(get("/api/monitor/models")).andExpect(status().isOk());
        mockMvc.perform(get("/api/monitor/usage/report").param("view", "user")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("普通用户：/stats 403、/models 403、/usage/report?view=user 403（跨用户聚合）")
    void normalUserForbidden() throws Exception {
        asAdmin(false, 2L);
        mockMvc.perform(get("/api/monitor/stats")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/monitor/models")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/monitor/usage/report").param("view", "user"))
                .andExpect(status().isForbidden());
        // view=day 所有登录用户可用
        mockMvc.perform(get("/api/monitor/usage/report").param("view", "day")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("/logs：普通用户请求体 userId=999 被服务端强制改写为自己（防横向读取）")
    void logsForceUserIdSelf() throws Exception {
        asAdmin(false, 2L);
        when(llmMonitorService.queryLogs(any())).thenReturn(stubPage());
        mockMvc.perform(post("/api/monitor/logs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":999,\"page\":1,\"size\":10}"))
                .andExpect(status().isOk());
        var captor = org.mockito.ArgumentCaptor.forClass(CallLogQuery.class);
        verify(llmMonitorService).queryLogs(captor.capture());
        assertEquals(2L, captor.getValue().getUserId(), "非 ADMIN 强制 userId=自己，请求字段不受信任");
    }

    @Test
    @DisplayName("/logs：解析不到身份（匿名）→ 403，不退化为全量查询")
    void logsAnonymousRejected() throws Exception {
        asAdmin(false, null);
        mockMvc.perform(post("/api/monitor/logs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"page\":1}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(llmMonitorService);
    }

    @Test
    @DisplayName("/logs：ADMIN 不改写请求 userId（可查全量）")
    void logsAdminKeepsRequestBody() throws Exception {
        asAdmin(true, 1L);
        when(llmMonitorService.queryLogs(any())).thenReturn(stubPage());
        mockMvc.perform(post("/api/monitor/logs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":999}"))
                .andExpect(status().isOk());
        var captor = org.mockito.ArgumentCaptor.forClass(CallLogQuery.class);
        verify(llmMonitorService).queryLogs(captor.capture());
        assertEquals(999L, captor.getValue().getUserId(), "ADMIN 全量查询语义保留");
    }
}
