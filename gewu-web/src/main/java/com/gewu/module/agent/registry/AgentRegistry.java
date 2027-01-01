package com.gewu.module.agent.registry;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.gewu.module.agent.definition.AgentConfig;
import com.gewu.module.agent.definition.AgentDefinition;
import com.gewu.module.agent.entity.AgentDefinitionEntity;
import com.gewu.module.agent.mapper.AgentDefinitionMapper;
import com.gewu.module.agent.tools.ToolRegistry;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Agent 注册中心
 *
 * 内存缓存 + 数据库持久化；启动时加载 enabled=true 的定义。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentRegistry {

    private final AgentDefinitionMapper agentDefinitionMapper;
    // V3.0.0 R8：定义版本快照（更新前留档被覆盖版）
    private final com.gewu.module.workflow.mapper.DefinitionVersionSnapshotMapper versionSnapshotMapper;
    private final ToolRegistry toolRegistry;
    // BUG-2 修复（冒烟实证）：改用 Spring 注入的 ObjectMapper（含 JSR310 模块）——
    // 裸 new ObjectMapper() 序列化含 LocalDateTime 的实体抛 Java 8 date/time 异常，
    // R8 定义快照静默失败（仅 WARN），版本链恒空、回滚 404
    private final com.fasterxml.jackson.databind.ObjectMapper springObjectMapper;
    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    /** Agent 内存缓存（仅启用项） */
    private final Map<String, AgentDefinition> agentCache = new ConcurrentHashMap<>();

    /**
     * 启动时加载所有启用的 Agent 到缓存
     */
    @PostConstruct
    public void init() {
        log.info("初始化 Agent 注册中心...");
        agentCache.clear();

        List<AgentDefinitionEntity> entities = agentDefinitionMapper.selectList(
                new LambdaQueryWrapper<AgentDefinitionEntity>()
                        .eq(AgentDefinitionEntity::getEnabled, 1));

        for (AgentDefinitionEntity entity : entities) {
            AgentDefinition definition = toDefinition(entity);
            agentCache.put(definition.getId(), definition);
        }

        log.info("已加载 {} 个 Agent 到缓存", agentCache.size());
    }

    /**
     * 注册 Agent（入库 + 缓存）
     */
    public AgentDefinition register(AgentDefinition definition) {
        AgentDefinitionEntity entity = toEntity(definition);
        if (entity.getCreateTime() == null) {
            entity.setCreateTime(LocalDateTime.now());
        }
        if (entity.getUpdateTime() == null) {
            entity.setUpdateTime(LocalDateTime.now());
        }
        agentDefinitionMapper.insert(entity);
        agentCache.put(definition.getId(), definition);
        log.info("注册 Agent: {} ({})", definition.getName(), definition.getId());
        return definition;
    }

    /**
     * 更新 Agent
     */
    public AgentDefinition update(AgentDefinition definition) {
        // V3.0.0 R8：更新前快照被覆盖版（审计可追溯；Agent 定义含 system_prompt/tool_ids/config 全字段）
        try {
            AgentDefinitionEntity prev = agentDefinitionMapper.selectById(definition.getId());
            if (prev != null) {
                var snap = new com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity();
                snap.setResourceType("agent");
                snap.setResourceId(definition.getId());
                // Agent version 为语义化字符串（无单调数字）——快照序号取该资源现有快照 max+1
                var existing = versionSnapshotMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity>()
                        .eq(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getResourceType, "agent")
                        .eq(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getResourceId, definition.getId())
                        .orderByDesc(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getVersionNo)
                        .last("LIMIT 1"));
                int seq = existing.isEmpty() ? 1 : existing.get(0).getVersionNo() + 1;
                snap.setVersionNo(seq);
                snap.setSnapshotJson(objectMapper.writeValueAsString(toDefinition(prev)));
                versionSnapshotMapper.insert(snap);
            }
        } catch (Exception e) {
            log.warn("[R8] Agent 定义快照失败（不阻断更新）：{}", e.getMessage());
        }
        AgentDefinitionEntity entity = toEntity(definition);
        entity.setUpdateTime(LocalDateTime.now());
        agentDefinitionMapper.updateById(entity);
        agentCache.put(definition.getId(), definition);
        log.info("更新 Agent: {} ({})", definition.getName(), definition.getId());
        return definition;
    }

    /**
     * 启用/禁用（只更新 enabled 字段，避免整行 JSON 字段回写问题）
     */
    public void setEnabled(String id, boolean enabled) {
        LambdaUpdateWrapper<AgentDefinitionEntity> wrapper = new LambdaUpdateWrapper<AgentDefinitionEntity>()
                .eq(AgentDefinitionEntity::getId, id)
                .set(AgentDefinitionEntity::getEnabled, enabled ? 1 : 0)
                .set(AgentDefinitionEntity::getUpdateTime, LocalDateTime.now());
        agentDefinitionMapper.update(null, wrapper);

        if (enabled) {
            AgentDefinitionEntity refreshed = agentDefinitionMapper.selectById(id);
            if (refreshed != null) {
                agentCache.put(id, toDefinition(refreshed));
            }
        } else {
            agentCache.remove(id);
        }
        log.info("设置 Agent {} enabled={}", id, enabled);
    }

    /**
     * 删除 Agent
     */
    public void delete(String id) {
        agentDefinitionMapper.deleteById(id);
        agentCache.remove(id);
        log.info("删除 Agent: {}", id);
    }

    /**
     * 获取 Agent（缓存 → DB）
     */
    /** V3.0.0 R9 T9.4：Agent 是否受限（requires_authorization=1 需授权） */
    /** V3.0.0 R10：Bot/Agent 归属租户（definition 行 tenant_id；查无返回 null） */
    public Long tenantOf(String id) {
        try {
            var e = agentDefinitionMapper.selectById(id);
            return e != null ? e.getTenantId() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * COLL-01：按名称查定义 id（@提及名称解析兜底）。名称唯一约束
     * （uk name）保证至多一条；未命中返回 null。
     */
    public String findIdByName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        AgentDefinitionEntity e = agentDefinitionMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AgentDefinitionEntity>()
                        .eq(AgentDefinitionEntity::getName, name)
                        .last("LIMIT 1"));
        return e != null ? e.getId() : null;
    }

    public boolean isRestricted(String id) {
        AgentDefinitionEntity e = agentDefinitionMapper.selectById(id);
        return e != null && Integer.valueOf(1).equals(e.getRequiresAuthorization());
    }

    public AgentDefinition get(String id) {
        AgentDefinition definition = agentCache.get(id);
        if (definition != null) {
            return definition;
        }
        AgentDefinitionEntity entity = agentDefinitionMapper.selectById(id);
        if (entity != null) {
            definition = toDefinition(entity);
            if (Integer.valueOf(1).equals(entity.getEnabled())) {
                agentCache.put(id, definition);
            }
            return definition;
        }
        return null;
    }

    /**
     * 所有 Agent（含禁用，管理页用）
     */
    public List<AgentDefinition> listAll() {
        List<AgentDefinitionEntity> entities = agentDefinitionMapper.selectList(
                new LambdaQueryWrapper<AgentDefinitionEntity>().orderByAsc(AgentDefinitionEntity::getCreateTime));
        List<AgentDefinition> result = new ArrayList<>();
        for (AgentDefinitionEntity e : entities) {
            result.add(toDefinition(e));
        }
        return result;
    }

    /**
     * 已启用 Agent（缓存）
     */
    public List<AgentDefinition> listEnabled() {
        return new ArrayList<>(agentCache.values());
    }

    /**
     * Agent 绑定的工具规格
     */
    public List<dev.langchain4j.agent.tool.ToolSpecification> getToolSpecifications(String agentId) {
        AgentDefinition definition = get(agentId);
        if (definition == null) {
            return Collections.emptyList();
        }
        List<dev.langchain4j.agent.tool.ToolSpecification> bound =
                toolRegistry.getSpecifications(definition.getToolIds());
        // V2.11.0 R3/T3.1：allowedTools 是定义级第二道白名单（null/空 = 不额外限制）。
        // 与 toolIds 取交集——白名单外工具对 LLM 不可见。
        java.util.List<String> allowedTools = definition.getConfig() != null
                ? definition.getConfig().getAllowedTools() : null;
        if (allowedTools == null || allowedTools.isEmpty()) {
            return bound;
        }
        java.util.Set<String> allowed = new java.util.HashSet<>(allowedTools);
        return bound.stream().filter(spec -> allowed.contains(spec.name())).toList();
    }

    /**
     * V2.11.0 R3/T3.1：执行前白名单复核（deep defense）——模型理论上只能请求 specs 内的工具，
     * 但 prompt 注入/模型幻觉仍可能发出未绑定工具名；派发子 Agent 亦复用本判定。
     *
     * @return true = 该工具在 definition.toolIds ∩ allowedTools 内
     */
    public boolean isToolAllowed(AgentDefinition definition, String toolName) {
        if (definition == null || toolName == null) {
            return false;
        }
        List<String> bound = definition.getToolIds();
        if (bound == null || bound.isEmpty() || !bound.contains(toolName)) {
            return false;
        }
        List<String> allowedTools = definition.getConfig() != null
                ? definition.getConfig().getAllowedTools() : null;
        return allowedTools == null || allowedTools.isEmpty() || allowedTools.contains(toolName);
    }

    /**
     * 重新加载缓存
     */
    public void reload() {
        init();
    }

    /**
     * V3.0.1 B4.2：R8 存量 Agent 定义快照 backfill——对无任何快照的 agent_definition 补建 v1 快照。
     *
     * <p>幂等：只补无快照的定义（有任意版本快照即跳过）；快照 JSON 语义与 R8 更新路径一致
     * （{@link #toDefinition} 转换 + JSR310 mapper ISO 序列化），保证 rollback 反序列化可用。</p>
     *
     * <p>后台任务运行（无租户上下文 → 租户行过滤旁路），覆盖 enabled=0 的存量定义。</p>
     *
     * @return 本次补建的快照数量
     */
    public int backfillVersionSnapshots() {
        List<AgentDefinitionEntity> all = agentDefinitionMapper.selectList(null);
        int created = 0;
        for (AgentDefinitionEntity entity : all) {
            try {
                Long existing = versionSnapshotMapper.selectCount(
                        new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity>()
                                .eq(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getResourceType, "agent")
                                .eq(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getResourceId, entity.getId()));
                if (existing != null && existing > 0) {
                    continue;
                }
                var snap = new com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity();
                snap.setResourceType("agent");
                snap.setResourceId(entity.getId());
                snap.setVersionNo(1);
                snap.setSnapshotJson(objectMapper.writeValueAsString(toDefinition(entity)));
                snap.setOperator("system-backfill");
                versionSnapshotMapper.insert(snap);
                created++;
            } catch (Exception e) {
                // 单条失败跳过（不阻断其余补建；下次启动幂等重试）
                log.warn("[R8-backfill] Agent {} 快照补建失败（跳过）：{}", entity.getId(), e.getMessage());
            }
        }
        return created;
    }

    // ========== 转换方法 ==========

    private AgentDefinition toDefinition(AgentDefinitionEntity entity) {
        return AgentDefinition.builder()
                .id(entity.getId())
                .name(entity.getName())
                .description(entity.getDescription())
                .avatar(entity.getAvatar())
                .version(entity.getVersion())
                .type(entity.getType())
                .systemPrompt(entity.getSystemPrompt())
                .greeting(entity.getGreeting())
                .toolIds(parseToolIds(entity.getToolIds()))
                .config(parseConfig(entity.getConfig()))
                .enabled(Integer.valueOf(1).equals(entity.getEnabled()))
                .creatorId(entity.getCreatorId())
                .createdAt(toEpoch(entity.getCreateTime()))
                .updatedAt(toEpoch(entity.getUpdateTime()))
                .build();
    }

    private AgentDefinitionEntity toEntity(AgentDefinition definition) {
        AgentDefinitionEntity entity = new AgentDefinitionEntity();
        entity.setId(definition.getId());
        entity.setName(definition.getName());
        entity.setDescription(definition.getDescription());
        entity.setAvatar(definition.getAvatar());
        entity.setVersion(definition.getVersion() != null ? definition.getVersion() : "1.0.0");
        entity.setType(definition.getType() != null ? definition.getType() : "react");
        entity.setSystemPrompt(definition.getSystemPrompt());
        entity.setGreeting(definition.getGreeting());
        entity.setToolIds(toJson(definition.getToolIds()));
        entity.setConfig(toJson(definition.getConfig() != null ? definition.getConfig() : AgentConfig.builder().build()));
        entity.setEnabled(Boolean.TRUE.equals(definition.getEnabled()) ? 1 : 0);
        entity.setCreatorId(definition.getCreatorId());
        return entity;
    }

    private List<String> parseToolIds(String json) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            log.warn("解析 toolIds 失败: {}", json);
            return Collections.emptyList();
        }
    }

    private AgentConfig parseConfig(String json) {
        if (json == null || json.isEmpty()) {
            return AgentConfig.builder().build();
        }
        try {
            return objectMapper.readValue(json, AgentConfig.class);
        } catch (Exception e) {
            log.warn("解析 config 失败: {}", json);
            return AgentConfig.builder().build();
        }
    }

    private String toJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            log.warn("序列化失败", e);
            return null;
        }
    }

    private Long toEpoch(LocalDateTime t) {
        return t != null ? t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() : null;
    }
}
