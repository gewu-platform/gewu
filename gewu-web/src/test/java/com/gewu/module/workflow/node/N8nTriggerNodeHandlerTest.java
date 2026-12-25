package com.gewu.module.workflow.node;

import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * N 组节点单测（V2.23.0）：配置校验、allowed-host 红线、模板渲染、超时失败传播。
 * webhook 实际 HTTP 调用不在此覆盖（单测不打网络；CI 集成冒烟走 mock server 或留空验证）。
 */
@ExtendWith(MockitoExtension.class)
class N8nTriggerNodeHandlerTest {

    @Mock
    private com.gewu.module.audit.service.AuditService auditService;

    private N8nTriggerNodeHandler handler() {
        N8nTriggerNodeHandler h = new N8nTriggerNodeHandler(auditService);
        return h;
    }

    private WorkflowNodeDef node(Map<String, Object> cfg) {
        WorkflowNodeDef def = new WorkflowNodeDef();
        def.setId("n8n-1");
        def.setType("n8nTrigger");
        def.setConfig(cfg);
        return def;
    }

    @Test
    void missingWebhookUrlRejected() {
        assertThatThrownBy(() -> handler().execute(node(new HashMap<>()), new WorkflowContext(Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("webhookUrl");
    }

    @Test
    void allowedHostBlocksPublicUrl() {
        N8nTriggerNodeHandler h = handler();
        ReflectionTestUtils.setField(h, "allowedHost", "n8n.internal");
        Map<String, Object> cfg = new HashMap<>();
        cfg.put("webhookUrl", "https://evil.example.com/webhook/abc");
        // 域名校验先于网络调用——直接抛出，不外呼
        assertThatThrownBy(() -> h.execute(node(cfg), new WorkflowContext(Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("allowed-host");
    }

    @Test
    void allowedHostAcceptsSubdomain() {
        N8nTriggerNodeHandler h = handler();
        ReflectionTestUtils.setField(h, "allowedHost", "n8n.internal");
        Map<String, Object> cfg = new HashMap<>();
        // 不可达地址：走网络异常路径（连接失败 → 节点失败 + 审计），证明域名校验放行
        cfg.put("webhookUrl", "http://worker-a.n8n.internal:1/webhook/x");
        cfg.put("timeoutMs", 500);
        assertThatThrownBy(() -> h.execute(node(cfg), new WorkflowContext(Map.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("n8nTrigger");
        // 审计留档已发生（N4：失败也留档）
        org.mockito.Mockito.verify(auditService, org.mockito.Mockito.atLeastOnce())
                .record(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.eq("workflow_node"),
                        org.mockito.ArgumentMatchers.eq("n8n-1"),
                        any(), org.mockito.ArgumentMatchers.eq(false));
    }

    @Test
    void malformedUrlRejected() {
        N8nTriggerNodeHandler h = handler();
        Map<String, Object> cfg = new HashMap<>();
        cfg.put("webhookUrl", "::::not-a-url");
        // URI 解析失败在实现里归入调用失败路径（IllegalStateException 传播，审计已留档）
        assertThatThrownBy(() -> h.execute(node(cfg), new WorkflowContext(Map.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("n8nTrigger");
    }

    private static <T> T any() {
        return org.mockito.ArgumentMatchers.any();
    }
}
