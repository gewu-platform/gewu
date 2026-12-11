package com.gewu.module.workflow.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.module.workflow.entity.WorkflowRuntimeEntity;
import com.gewu.module.workflow.entity.WorkflowRuntimeNodeEntity;
import com.gewu.module.workflow.mapper.WorkflowRuntimeMapper;
import com.gewu.module.workflow.mapper.WorkflowRuntimeNodeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 工作流运行历史查询（V2.9.0 R2 T2.4）。
 */
@Service
@RequiredArgsConstructor
public class WorkflowRuntimeService {

    private final WorkflowRuntimeMapper runtimeMapper;
    private final WorkflowRuntimeNodeMapper nodeMapper;

    /** 运行历史（可选按 workflowId 过滤，最新在前，默认 50 条） */
    public List<WorkflowRuntimeEntity> listRuns(String workflowId, int limit) {
        return runtimeMapper.selectList(new LambdaQueryWrapper<WorkflowRuntimeEntity>()
                .eq(workflowId != null && !workflowId.isBlank(),
                        WorkflowRuntimeEntity::getWorkflowId, workflowId)
                .orderByDesc(WorkflowRuntimeEntity::getId)
                .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }

    /** P0/mid-06：按触发用户过滤的运行历史（非管理员视图；triggered_by NULL 的历史行不可见） */
    public List<WorkflowRuntimeEntity> listRunsByUser(String workflowId, Long userId, int limit) {
        return runtimeMapper.selectList(new LambdaQueryWrapper<WorkflowRuntimeEntity>()
                .eq(WorkflowRuntimeEntity::getTriggeredBy, userId)
                .eq(workflowId != null && !workflowId.isBlank(),
                        WorkflowRuntimeEntity::getWorkflowId, workflowId)
                .orderByDesc(WorkflowRuntimeEntity::getId)
                .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
    }

    /** 单次运行详情 */
    public WorkflowRuntimeEntity getRun(Long runtimeId) {
        return runtimeMapper.selectById(runtimeId);
    }

    /** 某次运行的逐节点轨迹（按记录序） */
    public List<WorkflowRuntimeNodeEntity> listRunNodes(Long runtimeId) {
        return nodeMapper.selectList(new LambdaQueryWrapper<WorkflowRuntimeNodeEntity>()
                .eq(WorkflowRuntimeNodeEntity::getRuntimeId, runtimeId)
                .orderByAsc(WorkflowRuntimeNodeEntity::getId));
    }
}
