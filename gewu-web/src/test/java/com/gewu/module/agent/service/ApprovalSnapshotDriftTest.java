package com.gewu.module.agent.service;

import com.gewu.module.agent.gateway.ToolApprovalGateway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.17.5/F2：审批后参数绑定校验（TOCTOU 防护）单元测试。
 *
 * <p>语义：审批快照（toolCallId/toolName/params）与执行请求逐项比对，
 * 任一漂移即拒；快照缺失/无 params 保守拒绝（fail-closed）。</p>
 */
class ApprovalSnapshotDriftTest {

    private final AgentService service = org.mockito.Mockito.mock(AgentService.class,
            org.mockito.Mockito.withSettings().defaultAnswer(org.mockito.Mockito.CALLS_REAL_METHODS));

    private ToolApprovalGateway.ApprovalRequest snapshot(String callId, String tool, Map<String, Object> params) {
        return ToolApprovalGateway.ApprovalRequest.builder()
                .toolCallId(callId).toolName(tool).params(params).build();
    }

    private dev.langchain4j.agent.tool.ToolExecutionRequest req(String callId, String tool, String argsJson) {
        return dev.langchain4j.agent.tool.ToolExecutionRequest.builder()
                .id(callId).name(tool).arguments(argsJson).build();
    }

    private boolean drifted(ToolApprovalGateway.ApprovalRequest s, dev.langchain4j.agent.tool.ToolExecutionRequest r) {
        return callReal(service, s, r);
    }

    private boolean callReal(AgentService svc, ToolApprovalGateway.ApprovalRequest s,
                             dev.langchain4j.agent.tool.ToolExecutionRequest r) {
        try {
            var m = AgentService.class.getDeclaredMethod("isApprovalSnapshotDrifted",
                    ToolApprovalGateway.ApprovalRequest.class, dev.langchain4j.agent.tool.ToolExecutionRequest.class);
            m.setAccessible(true);
            return (boolean) m.invoke(svc, s, r);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    @DisplayName("快照与请求一致 → 不漂移，放行")
    void consistentSnapshotPasses() {
        assertFalse(drifted(
                snapshot("c1", "search", Map.of("query", "gewu")),
                req("c1", "search", "{\"query\":\"gewu\"}")));
    }

    @Test
    @DisplayName("参数漂移 → 拒绝")
    void paramDriftRejected() {
        assertTrue(drifted(
                snapshot("c1", "search", Map.of("query", "gewu")),
                req("c1", "search", "{\"query\":\"OTHER\"}")));
    }

    @Test
    @DisplayName("工具名漂移 → 拒绝")
    void toolDriftRejected() {
        assertTrue(drifted(
                snapshot("c1", "search", Map.of("query", "gewu")),
                req("c1", "fetch_url", "{\"query\":\"gewu\"}")));
    }

    @Test
    @DisplayName("toolCallId 漂移 → 拒绝")
    void callIdDriftRejected() {
        assertTrue(drifted(
                snapshot("c1", "search", Map.of("query", "gewu")),
                req("c2", "search", "{\"query\":\"gewu\"}")));
    }

    @Test
    @DisplayName("快照缺失 → 保守拒绝（fail-closed）")
    void missingSnapshotRejected() {
        assertTrue(drifted(null, req("c1", "search", "{\"query\":\"gewu\"}")));
    }

    @Test
    @DisplayName("快照无 params → 保守拒绝（fail-closed）")
    void snapshotWithoutParamsRejected() {
        assertTrue(drifted(
                ToolApprovalGateway.ApprovalRequest.builder().toolCallId("c1").toolName("search").build(),
                req("c1", "search", "{\"query\":\"gewu\"}")));
    }
}
