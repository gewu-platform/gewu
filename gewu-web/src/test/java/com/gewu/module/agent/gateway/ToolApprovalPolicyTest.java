package com.gewu.module.agent.gateway;

import com.gewu.module.agent.tools.ToolRegistry;
import com.gewu.module.agent.tools.ToolRisk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R3/T3.3：审批策略三态（all / dangerous / none）+ null 旧语义零改变。
 */
class ToolApprovalPolicyTest {

    private ToolRegistry riskSource;
    private ToolApprovalGateway gateway;

    @BeforeEach
    void setUp() {
        riskSource = mock(ToolRegistry.class);
        gateway = new ToolApprovalGateway();
        gateway.setRiskSource(riskSource);
        when(riskSource.getRisk("calculator")).thenReturn(ToolRisk.SAFE);
        when(riskSource.getRisk("write_file")).thenReturn(ToolRisk.DANGEROUS);
        when(riskSource.has("calculator")).thenReturn(true);
        when(riskSource.has("write_file")).thenReturn(true);
        when(riskSource.has("unknown_tool")).thenReturn(false);
    }

    private ToolApprovalGateway.ApprovalResult check(String tool, Boolean requireApproval, String policy) {
        return gateway.check("tc-1", tool, "desc", Map.of(), "a-1", null, requireApproval, policy);
    }

    @Test
    void all_全部工具需审批_包括只读工具() {
        assertThat(check("calculator", false, "all").getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.APPROVAL_REQUIRED);
    }

    @Test
    void dangerous_仅高危与未分级工具需审批() {
        assertThat(check("calculator", false, "dangerous").getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.AUTO_APPROVED);
        assertThat(check("write_file", false, "dangerous").getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.APPROVAL_REQUIRED);
        assertThat(check("unknown_tool", false, "dangerous").getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.APPROVAL_REQUIRED);
    }

    @Test
    void none_免审批_含高危工具() {
        assertThat(check("write_file", true, "none").getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.AUTO_APPROVED);
        assertThat(check("calculator", true, "none").getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.AUTO_APPROVED);
    }

    @Test
    void null策略_沿用旧语义_DANGEROUS管理员兜底仍生效() {
        // requireApproval=false 旧语义：只读放行，但 DANGEROUS 仍无条件审批
        assertThat(check("calculator", false, null).getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.AUTO_APPROVED);
        assertThat(check("write_file", false, null).getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.APPROVAL_REQUIRED);
        // requireApproval=true 旧语义：全部审批
        assertThat(check("calculator", true, null).getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.APPROVAL_REQUIRED);
    }

    @Test
    void 未知策略值_回落旧语义不改变默认行为() {
        assertThat(check("calculator", false, "typo").getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.AUTO_APPROVED);
        assertThat(check("write_file", false, "typo").getStatus())
                .isEqualTo(ToolApprovalGateway.ApprovalStatus.APPROVAL_REQUIRED);
    }
}
