package com.gewu.module.workflow.service;

import com.gewu.common.BizException;
import com.gewu.module.workflow.engine.WorkflowGraph;
import com.gewu.module.workflow.entity.WorkflowDefinitionEntity;
import com.gewu.module.workflow.mapper.WorkflowDefinitionMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 工作流定义管理服务（V2.22.0 R-A TA3）：定义 CRUD 写路径 + registry 缓存失效单点。
 *
 * <p>写语义：保存（新建/更新）后 {@code reload()} 整体重建快照——定义量级为个位数到十位数，
 * 全量重建成本可忽略，换取快照一致性最简单的心智模型；删除后同样 reload。</p>
 *
 * <p>TA4 引用语义（复核确认）：有运行历史（workflow_runtime.workflow_id 引用）的定义
 * <b>禁删</b>（409 语义 BizException）——运行历史是审计留档，禁删比软删简单且不留悬空引用；
 * 无历史可物理删除。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkflowDefinitionService {

    private final WorkflowDefinitionMapper definitionMapper;
    private final WorkflowDefinitionRegistry definitionRegistry;
    private final WorkflowRuntimeService runtimeService;
    // V3.0.0 R3.5：定义版本快照（更新前留档被覆盖版）
    private final com.gewu.module.workflow.mapper.DefinitionVersionSnapshotMapper snapshotMapper;

    /** 新建或更新定义（以 JSON 内 id 为准；更新时 version+1）。返回保存后的图。 */
    public WorkflowGraph save(String graphJson, String operator) {
        WorkflowGraph graph = WorkflowGraph.fromJson(graphJson); // 结构校验 fail-fast
        WorkflowDefinitionEntity existing = definitionMapper.selectById(graph.getId());
        // V3.0.0 R3.5：更新前快照被覆盖版（审计可追溯谁在何时覆盖了什么）
        if (existing != null) {
            snapshot(TYPE_WORKFLOW, graph.getId(), existing.getVersion(), existing.getGraphJson(), operator);
        }
        WorkflowDefinitionEntity row = new WorkflowDefinitionEntity();
        row.setId(graph.getId());
        row.setName(graph.getName());
        row.setGraphJson(graphJson);
        row.setEnabled(1);
        if (existing == null) {
            row.setVersion(1);
            row.setCreatorId(operator);
            row.setCreateTime(LocalDateTime.now());
            row.setUpdateTime(LocalDateTime.now());
            definitionMapper.insert(row);
        } else {
            row.setVersion(existing.getVersion() + 1);
            row.setCreatorId(existing.getCreatorId());
            row.setCreateTime(existing.getCreateTime());
            row.setUpdateTime(LocalDateTime.now());
            definitionMapper.updateById(row);
        }
        definitionRegistry.reload();
        log.info("[R-A] 工作流定义已保存：id={} version={} operator={}", graph.getId(), row.getVersion(), operator);
        return graph;
    }

    private static final String TYPE_WORKFLOW = "workflow";

    private void snapshot(String type, String resourceId, int versionNo, String json, String operator) {
        var row = new com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity();
        row.setResourceType(type);
        row.setResourceId(resourceId);
        row.setVersionNo(versionNo);
        row.setSnapshotJson(json);
        row.setOperator(operator);
        snapshotMapper.insert(row);
    }

    /** V3.0.0 R3.5：回滚到指定版本快照——回滚本身走 save 链路（version+1 + 被覆盖版快照留痕） */
    @Transactional
    public WorkflowGraph rollback(String id, int targetVersion, String operator) {
        var snaps = snapshotMapper.selectList(new LambdaQueryWrapper<com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity>()
                .eq(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getResourceType, TYPE_WORKFLOW)
                .eq(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getResourceId, id)
                .eq(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getVersionNo, targetVersion)
                .orderByDesc(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getId)
                .last("LIMIT 1"));
        if (snaps.isEmpty()) {
            throw new BizException(404, "快照不存在: " + id + " v" + targetVersion);
        }
        return save(snaps.get(0).getSnapshotJson(), operator);
    }

    /** 快照历史（倒序） */
    public List<com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity> snapshotHistory(String id) {
        return snapshotMapper.selectList(new LambdaQueryWrapper<com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity>()
                .eq(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getResourceType, TYPE_WORKFLOW)
                .eq(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getResourceId, id)
                .orderByDesc(com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity::getVersionNo));
    }

    /** 删除定义：有运行历史禁删（审计留档保护），无历史物理删除。 */
    public void delete(String id) {
        WorkflowDefinitionEntity row = definitionMapper.selectById(id);
        if (row == null) {
            throw new BizException(404, "工作流定义不存在: " + id);
        }
        if (!runtimeService.listRuns(id, 1).isEmpty()) {
            throw new BizException(409, "工作流 [" + id + "] 存在运行历史，禁止删除（审计留档保护）；可改为 enabled=0 禁用");
        }
        definitionMapper.deleteById(id);
        definitionRegistry.reload();
        log.info("[R-A] 工作流定义已删除：id={}", id);
    }

    /** 启用/禁用（禁用为删除的替代出口：保留定义与历史，registry 不加载）。 */
    public void setEnabled(String id, int enabled) {
        WorkflowDefinitionEntity row = definitionMapper.selectById(id);
        if (row == null) {
            throw new BizException(404, "工作流定义不存在: " + id);
        }
        row.setEnabled(enabled);
        row.setUpdateTime(LocalDateTime.now());
        definitionMapper.updateById(row);
        definitionRegistry.reload();
        log.info("[R-A] 工作流定义启停：id={} enabled={}", id, enabled);
    }

    /** 定义行列表（管理面：含禁用行与 version/creator 元数据；registry.list() 仅启用图）。 */
    public List<WorkflowDefinitionEntity> listRows() {
        return definitionMapper.selectList(new LambdaQueryWrapper<WorkflowDefinitionEntity>()
                .orderByAsc(WorkflowDefinitionEntity::getId));
    }
}
