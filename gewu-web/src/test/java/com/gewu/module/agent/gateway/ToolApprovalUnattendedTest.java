package com.gewu.module.agent.gateway;

import com.gewu.module.agent.gateway.ToolApprovalGateway.ApprovalResult;
import com.gewu.module.agent.gateway.ToolApprovalGateway.ApprovalStatus;
import com.gewu.module.agent.tools.ToolRegistry;
import com.gewu.module.agent.tools.ToolRisk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V2.12.0 R5/T5.2：无人值守审批策略单测（纯逻辑）。
 *
 * <p>红线：unattended=false 时与既有语义完全一致（手动 chat 链路审批零改变）；
 * unattended=true（仅调度触发链路）时审批类工具自动跳过并留档，绝不挂死。</p>
 */
class ToolApprovalUnattendedTest {

    private ToolApprovalGateway gateway;
    private ToolRegistry riskSource;

    @BeforeEach
    void setUp() {
        gateway = new ToolApprovalGateway();
        riskSource = mock(ToolRegistry.class);
        when(riskSource.getRisk("search")).thenReturn(ToolRisk.SAFE);
        when(riskSource.getRisk("write_file")).thenReturn(ToolRisk.DANGEROUS);
        when(riskSource.getRisk("calculator")).thenReturn(ToolRisk.SAFE);
        when(riskSource.has("search")).thenReturn(true);
        when(riskSource.has("write_file")).thenReturn(true);
        when(riskSource.has("calculator")).thenReturn(true);
        gateway.setRiskSource(riskSource);
    }

    private ApprovalResult check(String tool, boolean unattended) {
        return gateway.check("tc-1", tool, tool, Map.of(), "a-1", "s-1",
                null, null, unattended);
    }

    @Test
    void 手动链路审批语义零改变_search仍需审批并入队() {
        ApprovalResult result = check("search", false);

        assertThat(result.getStatus()).isEqualTo(ApprovalStatus.APPROVAL_REQUIRED);
        assertThat(gateway.getPendingApprovals()).containsKey("tc-1");
    }

    @Test
    void 无人值守_审批类工具自动跳过且不产生挂起项() {
        ApprovalResult result = check("search", true);

        assertThat(result.getStatus()).isEqualTo(ApprovalStatus.UNATTENDED_SKIPPED);
        assertThat(result.getMessage()).contains("无人值守");
        // 绝不挂死：撤销已入队的待审批请求
        assertThat(gateway.getPendingApprovals()).doesNotContainKey("tc-1");
    }

    @Test
    void 无人值守_DANGEROUS高危兜底同样跳过() {
        ApprovalResult result = check("write_file", true);

        assertThat(result.getStatus()).isEqualTo(ApprovalStatus.UNATTENDED_SKIPPED);
        assertThat(gateway.getPendingApprovals()).doesNotContainKey("tc-1");
    }

    @Test
    void 无人值守_只读工具照常放行_Agent免审批策略照常生效() {
        // 只读工具：无人值守下照常 AUTO_APPROVED（不受跳过策略影响）
        assertThat(check("calculator", true).getStatus()).isEqualTo(ApprovalStatus.AUTO_APPROVED);

        // Agent 级免审批策略（requireApproval=false）：无人值守下照常放行
        ApprovalResult trusted = gateway.check("tc-2", "search", "search", Map.of(),
                "a-1", "s-1", false, null, true);
        assertThat(trusted.getStatus()).isEqualTo(ApprovalStatus.AUTO_APPROVED);
    }
}
