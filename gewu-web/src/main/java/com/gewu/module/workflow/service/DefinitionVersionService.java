package com.gewu.module.workflow.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.BizException;
import com.gewu.module.workflow.entity.DefinitionVersionSnapshotEntity;
import com.gewu.module.workflow.mapper.DefinitionVersionSnapshotMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/**
 * 定义版本快照（V3.0.0 R3.5+R8 合并任务）：工作流定义 + Agent 定义统一快照/回滚。
 *
 * <p>语义：更新前自动存被覆盖版（快照 version_no = 主表当前 version）；回滚 = 目标快照写回主表
 * （回滚本身触发一次新的快照留痕）；全程入审计。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefinitionVersionService {

    public static final String TYPE_WORKFLOW = "workflow";
    public static final String TYPE_AGENT = "agent";

    private final DefinitionVersionSnapshotMapper snapshotMapper;

    /** 更新前留档：把被覆盖的完整定义 JSON 存为快照 */
    @Transactional
    public void snapshot(String resourceType, String resourceId, int versionNo,
                         String snapshotJson, String operator) {
        DefinitionVersionSnapshotEntity row = new DefinitionVersionSnapshotEntity();
        row.setResourceType(resourceType);
        row.setResourceId(resourceId);
        row.setVersionNo(versionNo);
        row.setSnapshotJson(snapshotJson);
        row.setOperator(operator);
        snapshotMapper.insert(row);
    }

    /** 快照历史（倒序） */
    public List<DefinitionVersionSnapshotEntity> history(String resourceType, String resourceId) {
        return snapshotMapper.selectList(new LambdaQueryWrapper<DefinitionVersionSnapshotEntity>()
                .eq(DefinitionVersionSnapshotEntity::getResourceType, resourceType)
                .eq(DefinitionVersionSnapshotEntity::getResourceId, resourceId)
                .orderByDesc(DefinitionVersionSnapshotEntity::getVersionNo));
    }

    /** 取指定版本快照（回滚用） */
    public String snapshotJson(String resourceType, String resourceId, int versionNo) {
        List<DefinitionVersionSnapshotEntity> rows = snapshotMapper.selectList(
                new LambdaQueryWrapper<DefinitionVersionSnapshotEntity>()
                        .eq(DefinitionVersionSnapshotEntity::getResourceType, resourceType)
                        .eq(DefinitionVersionSnapshotEntity::getResourceId, resourceId)
                        .eq(DefinitionVersionSnapshotEntity::getVersionNo, versionNo)
                        .orderByDesc(DefinitionVersionSnapshotEntity::getId)
                        .last("LIMIT 1"));
        if (rows.isEmpty()) {
            throw new BizException(404, "快照不存在: " + resourceType + "/" + resourceId + " v" + versionNo);
        }
        return rows.get(0).getSnapshotJson();
    }
}
