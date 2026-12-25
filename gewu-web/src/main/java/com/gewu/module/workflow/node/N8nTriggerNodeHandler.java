package com.gewu.module.workflow.node;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.audit.service.AuditService;
import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V2.23.0 N2/N3/N4：n8n 触发节点——管理员侧静默后台（SUL 合规窄定位）。
 *
 * <p>许可红线（2026-12-25 官方 License FAQ 核验，docs/plan/V2.23.0-PLAN.md N 组）：</p>
 * <ul>
 *   <li>n8n 仅作为静默后台：只有 gewu 后端调用 n8n webhook，终端用户从不接触 n8n UI、
 *       不配置 n8n 工作流——官方 FAQ 明确允许（「use n8n behind the scenes in your own product」）</li>
 *   <li>禁止经本节点让用户/Agent 配置 n8n 工作流（SUL 明确禁止，Enterprise 付费场景）</li>
 *   <li>n8n 端点仅内网绑定（compose 不映射公网端口），凭据走 gewu 配置不下发前端</li>
 * </ul>
 *
 * <p>config：webhookUrl（必填，n8n Webhook 节点的 Production URL）/ payload（可选对象模板，
 * 值经 ctx.render 渲染）/ timeoutMs（可选，默认 30s）。执行即 POST 调用并留审计（N4）。</p>
 *
 * <p>输出：n8n 响应 JSON 字符串（写 outputKey，下游 LLM 节点经模板引用）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class N8nTriggerNodeHandler implements WorkflowNodeHandler {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AuditService auditService;

    /** n8n 静默后台基址校验开关（N1 红线：生产环境应绑定内网域名；留空=跳过校验） */
    @Value("${gewu.n8n.allowed-host:}")
    private String allowedHost;

    @Override
    public String type() {
        return "n8nTrigger";
    }

    @Override
    public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
        String webhookUrl = node.cfgString("webhookUrl");
        if (webhookUrl == null || webhookUrl.isBlank()) {
            throw new IllegalArgumentException("n8nTrigger 节点 [" + node.getId() + "] 缺少 webhookUrl 配置");
        }
        validateIntranetHost(node.getId(), webhookUrl);

        // payload 对象模板：值经 ctx.render 渲染（与 ToolNodeHandler args 同约定）
        Map<String, Object> payload = new LinkedHashMap<>();
        Object payloadCfg = node.getConfig().get("payload");
        if (payloadCfg instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                Object v = e.getValue();
                payload.put(String.valueOf(e.getKey()),
                        v instanceof String s ? ctx.render(s) : v);
            }
        }

        long timeoutMs = node.getConfig().get("timeoutMs") instanceof Number n ? n.longValue() : 30_000L;
        long startedAt = System.currentTimeMillis();
        String responseBody;
        String error = null;
        try {
            RestClient client = RestClient.builder()
                    .requestFactory(new org.springframework.http.client.SimpleClientHttpRequestFactory() {{
                        setConnectTimeout((int) Math.min(timeoutMs, 10_000));
                        setReadTimeout((int) timeoutMs);
                    }})
                    .build();
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            ResponseEntity<String> resp = client.post()
                    .uri(URI.create(webhookUrl))
                    .headers(h -> h.addAll(headers))
                    .body(objectMapper.writeValueAsString(payload))
                    .retrieve()
                    .toEntity(String.class);
            responseBody = resp.getBody() == null ? "" : resp.getBody();
            // n8n webhook 非预期状态码按失败处理（触发成功通常 200）
            if (!resp.getStatusCode().is2xxSuccessful()) {
                error = "n8n webhook 返回 " + resp.getStatusCode().value();
            }
        } catch (Exception e) {
            error = e.getMessage();
            responseBody = "";
            log.warn("[N3] n8n webhook 调用失败（留审计后按节点失败传播）：node={}, err={}",
                    node.getId(), e.getMessage());
        }

        long elapsed = System.currentTimeMillis() - startedAt;
        // N4 审计：与 C2 体系同口径（server/workflow id/耗时/结果摘要不落敏感正文）
        recordAudit(node, webhookUrl, elapsed, error, responseBody);

        if (error != null) {
            throw new IllegalStateException("n8nTrigger 节点 [" + node.getId() + "] 调用失败: " + error);
        }
        return responseBody;
    }

    /** N1 红线执行点：配置了 allowed-host 时，webhook 域名必须命中（防误配公网 n8n） */
    private void validateIntranetHost(String nodeId, String webhookUrl) {
        if (allowedHost == null || allowedHost.isBlank()) {
            return;
        }
        try {
            String host = URI.create(webhookUrl).getHost();
            if (host == null || (!host.equals(allowedHost) && !host.endsWith("." + allowedHost))) {
                throw new IllegalArgumentException("n8nTrigger 节点 [" + nodeId
                        + "] webhook 域名不在允许范围（gewu.n8n.allowed-host=" + allowedHost + "）: " + host);
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("n8nTrigger 节点 [" + nodeId + "] webhookUrl 非法: " + webhookUrl);
        }
    }

    private void recordAudit(WorkflowNodeDef node, String webhookUrl, long elapsed,
                             String error, String responseBody) {
        try {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("nodeId", node.getId());
            detail.put("nodeType", "n8nTrigger");
            try {
                detail.put("host", URI.create(webhookUrl).getHost());
            } catch (Exception ignore) {
                detail.put("host", "");
            }
            detail.put("elapsedMs", elapsed);
            detail.put("status", error == null ? "success" : "error");
            if (error != null) {
                detail.put("error", error);
            } else {
                detail.put("resultPreview", responseBody.length() > 200
                        ? responseBody.substring(0, 200) : responseBody);
            }
            auditService.record("workflow.n8n.trigger", "workflow_node",
                    node.getId(), detail, error == null);
        } catch (Exception e) {
            // 审计失败不阻断节点结果（留档旁路语义，与全仓一致）
            log.warn("[N4] n8n 触发审计留档失败：node={}, err={}", node.getId(), e.getMessage());
        }
    }
}
