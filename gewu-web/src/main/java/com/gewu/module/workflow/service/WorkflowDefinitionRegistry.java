package com.gewu.module.workflow.service;

import com.gewu.module.workflow.engine.WorkflowGraph;
import com.gewu.module.workflow.mapper.WorkflowDefinitionMapper;
import com.gewu.module.workflow.entity.WorkflowDefinitionEntity;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作流定义注册中心（V2.22.0 R-A 迁库改造；V2.9.0 R2 初建）。
 *
 * <p>定义现以 DB 表 {@code workflow_definition} 为唯一真相源（graph_json 列存完整
 * WorkflowGraph JSON）。本类维持「不可变快照 + volatile 引用整体替换」的读模型：
 * 启动全量加载，写路径（服务层增删改）经 {@link #reload()} 主动失效重建，
 * <b>删除原 60s 定时轮询</b>（@Scheduled 已移除——TRUST-MODEL 扩容禁区清单对应项随迁库解除）。</p>
 *
 * <p><b>接口签名不变承诺</b>：{@link #list()} / {@link #get(String)} 语义与文件形态完全一致
 * （调用方零改动：WorkflowController / ScheduleExecutionService / ScheduleManageService）。</p>
 *
 * <p>历史：V2.9.0 R2 初建（文件形态）；P1/mid-04 改不可变快照；V2.22.0 R-A 迁库。</p>
 */
@Slf4j
@Service
public class WorkflowDefinitionRegistry {

    private final WorkflowDefinitionMapper definitionMapper;

    /** 不可变快照（volatile 引用整体替换，copy-on-write） */
    private volatile Map<String, WorkflowGraph> snapshot = Map.of();

    public WorkflowDefinitionRegistry(WorkflowDefinitionMapper definitionMapper) {
        this.definitionMapper = definitionMapper;
    }

    @PostConstruct
    void loadOnStartup() {
        reload();
    }

    /**
     * 从 DB 全量重建快照（写路径调用；启动时调用一次）。
     * enabled=0 的定义不加载（禁用后运行/调度受理自然失败）；
     * graph_json 结构非法的行跳过并告警，不阻断其余定义加载（与文件形态失败隔离语义一致）。
     */
    public synchronized void reload() {
        Map<String, WorkflowGraph> next = new LinkedHashMap<>();
        try {
            List<WorkflowDefinitionEntity> rows = definitionMapper.selectList(
                    new LambdaQueryWrapper<WorkflowDefinitionEntity>()
                            .eq(WorkflowDefinitionEntity::getEnabled, 1)
                            .orderByAsc(WorkflowDefinitionEntity::getId));
            for (WorkflowDefinitionEntity row : rows) {
                try {
                    WorkflowGraph graph = WorkflowGraph.fromJson(row.getGraphJson());
                    next.put(graph.getId(), graph);
                } catch (Exception e) {
                    log.warn("[R-A] 工作流定义 [{}] 加载失败（跳过）：{}", row.getId(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("[R-A] 工作流定义加载失败（保留旧快照）：{}", e.getMessage());
            return;
        }
        snapshot = Map.copyOf(next);
        log.info("[R-A] 工作流定义已从 DB 加载 {} 个", next.size());
    }

    /** 全量定义（按 id 序；读不可变快照，零 IO） */
    public List<WorkflowGraph> list() {
        return List.copyOf(snapshot.values());
    }

    /** 按 ID 取定义，不存在返回 null（读不可变快照，零 IO） */
    public WorkflowGraph get(String id) {
        return snapshot.get(id);
    }
}
