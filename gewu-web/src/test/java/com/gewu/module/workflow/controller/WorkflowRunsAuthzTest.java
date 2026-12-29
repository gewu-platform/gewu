package com.gewu.module.workflow.controller;

import com.gewu.common.GlobalExceptionHandler;
import com.gewu.module.workflow.node.EndNodeHandler;
import com.gewu.module.workflow.node.KnowledgeRetrievalNodeHandler;
import com.gewu.module.workflow.node.LlmNodeHandler;
import com.gewu.module.workflow.node.StartNodeHandler;
import com.gewu.module.monitor.service.UsageQuotaService;
import com.gewu.module.workflow.entity.WorkflowRuntimeEntity;
import com.gewu.module.workflow.mapper.WorkflowRuntimeMapper;
import com.gewu.module.workflow.mapper.WorkflowRuntimeNodeMapper;
import com.gewu.module.workflow.service.WorkflowDefinitionRegistry;
import com.gewu.module.workflow.service.WorkflowDefinitionService;
import com.gewu.module.workflow.service.WorkflowRuntimeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V2.17.6 越权矩阵第二批：workflow runs 用户隔离（P0/mid-06 + V17 triggered_by）。
 *
 * <p>ADMIN 全量；普通用户仅自己触发的运行；未登录（userId=null）按触发人过滤自然空集。</p>
 */
@ExtendWith(MockitoExtension.class)
class WorkflowRunsAuthzTest {

    @Mock
    private WorkflowDefinitionRegistry definitionRegistry;

    @Mock
    private WorkflowDefinitionService definitionService;

    @Mock
    private WorkflowRuntimeService runtimeService;

    @Mock
    private WorkflowRuntimeMapper runtimeMapper;

    @Mock
    private WorkflowRuntimeNodeMapper runtimeNodeMapper;

    @Mock
    private LlmNodeHandler llmNodeHandler;

    @Mock
    private KnowledgeRetrievalNodeHandler knowledgeRetrievalNodeHandler;

    @Mock
    private StartNodeHandler startNodeHandler;

    @Mock
    private EndNodeHandler endNodeHandler;

    @Mock
    private UsageQuotaService usageQuotaService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new WorkflowController(
                        definitionRegistry, definitionService, runtimeService, runtimeMapper, runtimeNodeMapper,
                        llmNodeHandler, knowledgeRetrievalNodeHandler, startNodeHandler, endNodeHandler,
                        usageQuotaService,
                        mock(com.gewu.module.audit.service.AuditService.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        lenient().when(usageQuotaService.resolveCurrentUserId()).thenReturn(null);
    }

    @Test
    @DisplayName("V2.22.0 R-A: GET /definitions literal path wins over /{id} variable route")
    void definitionsListRouteNotShadowedByIdVariable() throws Exception {
        when(definitionService.listRows()).thenReturn(List.of());
        mockMvc.perform(get("/api/workflow/definitions")).andExpect(status().isOk());
        org.mockito.Mockito.verify(definitionService).listRows();
    }
    private WorkflowRuntimeEntity run(long id, Long triggeredBy) {
        WorkflowRuntimeEntity e = new WorkflowRuntimeEntity();
        e.setId(id);
        e.setTriggeredBy(triggeredBy);
        return e;
    }

    @Test
    @DisplayName("ADMIN：/runs 全量（listRuns 无 user 过滤）")
    void adminSeesAllRuns() throws Exception {
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(true);
        when(runtimeService.listRuns(isNull(), anyInt()))
                .thenReturn(List.of(run(1, null), run(2, 2L)));

        mockMvc.perform(get("/api/workflow/runs")).andExpect(status().isOk());
        verify(runtimeService).listRuns(isNull(), eq(50));
        verify(runtimeService, never()).listRunsByUser(any(), any(), anyInt());
    }

    @Test
    @DisplayName("普通用户：/runs 仅自己触发的运行（listRunsByUser）")
    void normalUserSeesOwnRuns() throws Exception {
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(false);
        when(usageQuotaService.resolveCurrentUserId()).thenReturn(7L);
        when(runtimeService.listRunsByUser(isNull(), eq(7L), anyInt()))
                .thenReturn(List.of(run(2, 7L)));

        mockMvc.perform(get("/api/workflow/runs")).andExpect(status().isOk());
        verify(runtimeService, never()).listRuns(any(), anyInt());
        verify(runtimeService).listRunsByUser(isNull(), eq(7L), eq(50));
    }

    @Test
    @DisplayName("未登录（userId=null）：listRunsByUser(null) 空集语义，不放行全量")
    void anonymousGetsFilteredNotAll() throws Exception {
        when(usageQuotaService.isCurrentUserAdmin()).thenReturn(false);
        when(usageQuotaService.resolveCurrentUserId()).thenReturn(null);
        when(runtimeService.listRunsByUser(isNull(), isNull(), anyInt()))
                .thenReturn(List.of());

        mockMvc.perform(get("/api/workflow/runs")).andExpect(status().isOk());
        verify(runtimeService, never()).listRuns(any(), anyInt());
    }
}
