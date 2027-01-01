package com.gewu.module.agent.controller;

import com.gewu.common.R;
import com.gewu.module.agent.definition.AgentConfig;
import com.gewu.module.agent.definition.AgentDefinition;
import com.gewu.module.agent.dto.AgentDefinitionRequest;
import com.gewu.module.agent.registry.AgentRegistry;
import com.gewu.module.audit.service.AuditService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Agent 定义管理 REST API（/api/agent）。
 *
 * <p>承载定义的新增/更新/删除/列表/已启用清单/启停/缓存重载共 7 个端点。
 * 写操作（创建/更新/删除/启停）均落审计日志。</p>
 *
 * <p>从原 AgentController（420 行 / 18 端点）按资源边界拆出；共享 /api/agent 前缀，
 * (verb, path) 与原实现逐一对应，前端无感知。</p>
 */
@Slf4j
@PreAuthorize("hasAuthority('agent:definitions:manage')")
@RestController
@RequestMapping("/api/agent")
@RequiredArgsConstructor
public class AgentDefinitionController {

    private final AgentRegistry agentRegistry;
    /** V2.4.0 C2：审计日志（定义写操作留痕；落库失败不影响业务） */
    private final AuditService auditService;

    // V3.0.0 R8：定义版本快照
    private final com.gewu.module.workflow.service.DefinitionVersionService versionService;
    /**
     * 创建定义
     */
    @PostMapping("/definitions")
    public R<AgentDefinition> createDefinition(@RequestBody AgentDefinitionRequest req, jakarta.servlet.http.HttpServletRequest request) {
        if (req.getName() == null || req.getName().isBlank()) {
            return R.error(400, "Agent 名称不能为空");
        }
        AgentDefinition definition = AgentDefinition.builder()
                .id(UUID.randomUUID().toString())
                .name(req.getName())
                .description(req.getDescription())
                .avatar(req.getAvatar())
                .systemPrompt(req.getSystemPrompt())
                .greeting(req.getGreeting())
                .toolIds(req.getToolIds())
                .config(AgentConfig.builder()
                        .modelId(req.getModelId())
                        .maxIterations(req.getMaxIterations())
                        .temperature(req.getTemperature())
                        .maxTokens(req.getMaxTokens())
                        .requireApproval(req.getRequireApproval())
                        .knowledgeDocumentIds(req.getKnowledgeDocumentIds())
                        .ragTopK(req.getRagTopK())
                        .knowledgeBaseIds(req.getKnowledgeBaseIds())
                        .allowedTools(req.getAllowedTools())
                        .sandboxPathAllowlist(req.getSandboxPathAllowlist())
                        .sandboxPathDenylist(req.getSandboxPathDenylist())
                        .approvalPolicy(req.getApprovalPolicy())
                        .role(req.getRole())
                        .allowedWorkers(req.getAllowedWorkers())
                        .skillIds(req.getSkillIds())
                        .build())
                .enabled(req.getEnabled() != null ? req.getEnabled() : true)
                .build();
        AgentDefinition created = agentRegistry.register(definition);
        // V2.4.0 C2：审计——Agent 定义创建（写在写操作成功之后，失败不记）
        // BUG-1 修复（冒烟实证）：Map.of 不允许 null 值——config.role 为 null（缺省创建）时
        // NPE 导致客户端 500 但定义已入库（先写库后审计），且 agent.create 审计永不落库。
        // 改 HashMap 容错。
        java.util.Map<String, String> auditDetail = new java.util.HashMap<>();
        auditDetail.put("name", definition.getName());
        auditDetail.put("role", definition.getConfig() == null ? null : definition.getConfig().getRole());
        auditService.record(request, "agent.create", "agent_definition", definition.getId(),
                auditDetail, true);
        return R.success(created);
    }

    /**
     * 更新定义
     */
    @PutMapping("/definitions")
    public R<AgentDefinition> updateDefinition(@RequestBody AgentDefinitionRequest req, jakarta.servlet.http.HttpServletRequest request) {
        if (req.getId() == null || agentRegistry.get(req.getId()) == null) {
            return R.error(400, "Agent 不存在: " + req.getId());
        }
        // P0 修复（隔离冒烟实证）：写路径租户归属校验——读路径有 TenantLine 过滤、写路径此前无归属校验，
        // 跨租户管理员可篡改任意租户的 Agent 定义（IDOR/BOLA，含 systemPrompt 提示注入面）。
        // 平台管理员（AdminAccounts 名单）跨租户治理放行；其余写者必须与目标定义同租户。
        java.util.Set<String> adminWriteBypass = java.util.Set.copyOf(
                com.gewu.infrastructure.security.AdminAccounts.USERNAMES);
        if (!adminWriteBypass.contains(request.getUserPrincipal().getName())) {
            Long targetTenant = agentRegistry.tenantOf(req.getId());
            Long callerTenant = com.gewu.infrastructure.tenant.TenantContext.isSet()
                    ? com.gewu.infrastructure.tenant.TenantContext.get() : null;
            if (targetTenant == null || callerTenant == null
                    || !targetTenant.equals(callerTenant)) {
                return R.error(404, "Agent 不存在: " + req.getId());
            }
        }
        AgentDefinition existing = agentRegistry.get(req.getId());
        AgentDefinition definition = AgentDefinition.builder()
                .id(req.getId())
                .name(req.getName() != null ? req.getName() : existing.getName())
                .description(req.getDescription())
                .avatar(req.getAvatar())
                .systemPrompt(req.getSystemPrompt())
                .greeting(req.getGreeting())
                .toolIds(req.getToolIds())
                .config(AgentConfig.builder()
                        .modelId(req.getModelId())
                        .maxIterations(req.getMaxIterations())
                        .temperature(req.getTemperature())
                        .maxTokens(req.getMaxTokens())
                        // P8b 三态语义：前端表单始终显式传 requireApproval，null = 清除回「继承默认」
                        .requireApproval(req.getRequireApproval())
                        .knowledgeDocumentIds(req.getKnowledgeDocumentIds())
                        .ragTopK(req.getRagTopK())
                        .knowledgeBaseIds(req.getKnowledgeBaseIds())
                        .allowedTools(req.getAllowedTools())
                        .sandboxPathAllowlist(req.getSandboxPathAllowlist())
                        .sandboxPathDenylist(req.getSandboxPathDenylist())
                        .approvalPolicy(req.getApprovalPolicy())
                        .role(req.getRole())
                        .allowedWorkers(req.getAllowedWorkers())
                        .skillIds(req.getSkillIds())
                        .build())
                .enabled(req.getEnabled() != null ? req.getEnabled() : existing.getEnabled())
                .creatorId(existing.getCreatorId())
                .build();
        AgentDefinition updated = agentRegistry.update(definition);
        // V2.4.0 C2：审计——Agent 定义更新（写在写操作成功之后，失败不记）
        auditService.record(request, "agent.update", "agent_definition", definition.getId(),
                java.util.Map.of("name", definition.getName()), true);
        return R.success(updated);
    }

    /**
     * 删除定义
     */
    @DeleteMapping("/definitions/{id}")
    public R<Void> deleteDefinition(@PathVariable String id, jakarta.servlet.http.HttpServletRequest request) {
        if (agentRegistry.get(id) == null) {
            return R.error(400, "Agent 不存在: " + id);
        }
        // P0 同款归属校验（delete 写路径）
        java.util.Set<String> adminDeleteBypass = java.util.Set.copyOf(
                com.gewu.infrastructure.security.AdminAccounts.USERNAMES);
        if (!adminDeleteBypass.contains(request.getUserPrincipal().getName())) {
            Long targetTenant = agentRegistry.tenantOf(id);
            Long callerTenant = com.gewu.infrastructure.tenant.TenantContext.isSet()
                    ? com.gewu.infrastructure.tenant.TenantContext.get() : null;
            if (targetTenant == null || callerTenant == null
                    || !targetTenant.equals(callerTenant)) {
                return R.error(404, "Agent 不存在: " + id);
            }
        }
        agentRegistry.delete(id);
        // V2.4.0 C2：审计——Agent 定义删除
        auditService.record(request, "agent.delete", "agent_definition", id, null, true);
        return R.success();
    }

    /**
     * 定义列表（含禁用）
     */
    @GetMapping("/definitions")
    public R<List<AgentDefinition>> listDefinitions() {
        return R.success(agentRegistry.listAll());
    }

    /**
     * 已启用定义列表（对话选择用）
     */
    @GetMapping("/definitions/enabled-list")
    public R<List<AgentDefinition>> listEnabledDefinitions() {
        return R.success(agentRegistry.listEnabled());
    }

    /**
     * 启用/禁用
     */
    @PutMapping("/definitions/{id}/enabled")
    public R<Void> setEnabled(@PathVariable String id, @RequestParam boolean enabled, jakarta.servlet.http.HttpServletRequest request) {
        if (agentRegistry.get(id) == null) {
            return R.error(400, "Agent 不存在: " + id);
        }
        agentRegistry.setEnabled(id, enabled);
        // V2.4.0 C2：审计——Agent 启停（写在成功路径，失败不记）
        auditService.record(request, enabled ? "agent.enable" : "agent.disable", "agent_definition", id,
                java.util.Map.of("enabled", enabled), true);
        return R.success();
    }

    /**
     * 重载缓存
     */
    @PostMapping("/definitions/reload")
    public R<Map<String, Object>> reload() {
        agentRegistry.reload();
        Map<String, Object> result = new HashMap<>();
        result.put("loaded", agentRegistry.listEnabled().size());
        return R.success(result);

}

    /** V3.0.0 R8：Agent 定义版本快照历史（倒序，含快照 JSON 全字段） */
    @GetMapping("/{id}/versions")
    public R<?> definitionVersions(@PathVariable String id) {
        return R.success(versionService.history(
                com.gewu.module.workflow.service.DefinitionVersionService.TYPE_AGENT, id));
    }

    /** V3.0.0 R8：回滚 Agent 定义到指定快照（回滚走 update 链路：再次快照留痕 + 审计） */
    @PostMapping("/{id}/rollback/{versionNo}")
    public R<?> rollbackDefinition(@PathVariable String id, @PathVariable int versionNo) {
        String json = versionService.snapshotJson(
                com.gewu.module.workflow.service.DefinitionVersionService.TYPE_AGENT, id, versionNo);
        AgentDefinition definition;
        try {
            // BUG-2 配套修复：裸 ObjectMapper 缺 JSR310 模块，AgentConfig 含 LocalDateTime 反序列化失败
            definition = new com.fasterxml.jackson.databind.ObjectMapper()
                    .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                    .disable(com.fasterxml.jackson.databind.DeserializationFeature.ADJUST_DATES_TO_CONTEXT_TIME_ZONE)
                    .readValue(json, AgentDefinition.class);
        } catch (Exception e) {
            throw new com.gewu.common.BizException(500, "快照反序列化失败: " + e.getMessage());
        }
        AgentDefinition rolled = agentRegistry.update(definition);
        auditService.record("agent.definition_rollback", "agent_definition", id,
                java.util.Map.of("targetVersion", versionNo), true);
        return R.success(rolled);
    }
}
