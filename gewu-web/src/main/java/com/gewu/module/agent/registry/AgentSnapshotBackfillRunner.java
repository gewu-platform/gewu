package com.gewu.module.agent.registry;

import com.gewu.module.audit.service.AuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * V3.0.1 B4.2：R8 存量 Agent 定义快照 backfill（应用启动任务）。
 *
 * <p>方案取舍：SQL 迁移（Flyway）内做 JSON 序列化不便（JSR310 语义无法在 SQL 侧复用），
 * 采用应用启动任务（ApplicationRunner）——快照 JSON 由 {@link AgentRegistry#backfillVersionSnapshots()}
 * 按既有 R8 更新路径同语义生成。</p>
 *
 * <p>幂等：只补无快照的 agent_definition 行；重复启动/重启零副作用。失败只 WARN 不阻断启动。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentSnapshotBackfillRunner implements ApplicationRunner {

    private final AgentRegistry agentRegistry;
    private final AuditService auditService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            int created = agentRegistry.backfillVersionSnapshots();
            if (created > 0) {
                auditService.record("agent.snapshot_backfill", "agent_definition", null,
                        java.util.Map.of("created", created), true);
            }
            log.info("[R8-backfill] 存量 Agent 定义快照补建完成：本次新增 {} 条", created);
        } catch (Exception e) {
            log.warn("[R8-backfill] 快照补建失败（不阻断启动）：{}", e.getMessage());
        }
    }
}
