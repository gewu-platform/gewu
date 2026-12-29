package com.gewu.module.workflow;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.module.workflow.engine.WorkflowGraph;
import com.gewu.module.workflow.entity.WorkflowDefinitionEntity;
import com.gewu.module.workflow.mapper.WorkflowDefinitionMapper;
import com.gewu.module.workflow.service.WorkflowDefinitionRegistry;
import com.gewu.module.workflow.service.WorkflowDefinitionService;
import com.gewu.module.workflow.service.WorkflowRuntimeService;
import static org.mockito.Mockito.mock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * V2.22.0 R-A：工作流定义迁库——Registry 快照语义与 DefinitionService 写路径单测。
 *
 * <p>关键回归点：① Registry 接口签名不变（list/get 语义同文件形态）；
 * ② graph_json 非法行跳过不阻断；③ enabled=0 不加载；
 * ④ 有运行历史禁删（409）；⑤ 写路径后 reload 重建快照。</p>
 */
@ExtendWith(MockitoExtension.class)
class WorkflowDefinitionRegistryTest {

    @Mock
    private WorkflowDefinitionMapper definitionMapper;

    @Mock
    private WorkflowRuntimeService runtimeService;

    private WorkflowDefinitionRegistry registry;
    private WorkflowDefinitionService service;

    private static final String LINEAR_JSON = """
            {
              "id": "demo-linear",
              "name": "线性直答（start → llm → end）",
              "nodes": [
                { "id": "start", "type": "start" },
                { "id": "answer", "type": "llm", "outputKey": "answer",
                  "config": { "prompt": "请用一句话回答：{{query}}" } },
                { "id": "end", "type": "end" }
              ],
              "edges": [
                { "source": "start", "target": "answer" },
                { "source": "answer", "target": "end" }
              ]
            }
            """;

    private WorkflowDefinitionEntity row(String id, String graphJson, int enabled) {
        WorkflowDefinitionEntity e = new WorkflowDefinitionEntity();
        e.setId(id);
        e.setName(id);
        e.setGraphJson(graphJson);
        e.setEnabled(enabled);
        e.setVersion(1);
        e.setCreatorId("system");
        return e;
    }

    @BeforeEach
    void setUp() {
        registry = new WorkflowDefinitionRegistry(definitionMapper);
        service = new WorkflowDefinitionService(definitionMapper, registry, runtimeService,
                mock(com.gewu.module.workflow.mapper.DefinitionVersionSnapshotMapper.class));
    }

    @Test
    void reloadLoadsEnabledRowsAndSkipsInvalidJson() {
        when(definitionMapper.selectList(any())).thenReturn(List.of(
                row("demo-linear", LINEAR_JSON, 1),
                row("broken", "{\"id\": \"broken\", \"nodes\": []}", 1), // 结构非法：缺 start/end
                row("disabled", LINEAR_JSON, 0)));

        registry.reload();

        assertThat(registry.get("demo-linear")).isNotNull();
        assertThat(registry.get("demo-linear").getName()).isEqualTo("线性直答（start → llm → end）");
        // 非法 JSON 行跳过（不抛出、不进快照）
        assertThat(registry.get("broken")).isNull();
        // enabled=0 不加载
        assertThat(registry.get("disabled")).isNull();
        assertThat(registry.list()).hasSize(1);
    }

    @Test
    void listAndGetReturnImmutableSnapshot() {
        when(definitionMapper.selectList(any())).thenReturn(List.of(row("demo-linear", LINEAR_JSON, 1)));
        registry.reload();

        List<WorkflowGraph> list = registry.list();
        assertThat(list).hasSize(1);
        // 不可变快照：修改返回列表不影响 registry
        assertThatThrownBy(() -> list.clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void saveInsertsNewDefinitionAndReloads() {
        when(definitionMapper.selectById("demo-linear")).thenReturn(null);
        when(definitionMapper.selectList(any())).thenReturn(List.of(row("demo-linear", LINEAR_JSON, 1)));

        WorkflowGraph saved = service.save(LINEAR_JSON, "tester");

        assertThat(saved.getId()).isEqualTo("demo-linear");
        assertThat(registry.get("demo-linear")).isNotNull(); // 写后快照已重建
    }

    @Test
    void saveRejectsInvalidGraphJson() {
        assertThatThrownBy(() -> service.save("{\"id\": \"bad\", \"nodes\": []}", "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("start");
    }

    @Test
    void deleteForbiddenWhenRunHistoryExists() {
        WorkflowDefinitionEntity existing = row("demo-linear", LINEAR_JSON, 1);
        when(definitionMapper.selectById("demo-linear")).thenReturn(existing);
        when(runtimeService.listRuns("demo-linear", 1)).thenReturn(List.of(new com.gewu.module.workflow.entity.WorkflowRuntimeEntity()));

        assertThatThrownBy(() -> service.delete("demo-linear"))
                .isInstanceOf(com.gewu.common.BizException.class)
                .hasMessageContaining("禁止删除");
    }

    @Test
    void deleteSucceedsWhenNoRunHistory() {
        WorkflowDefinitionEntity existing = row("fresh", LINEAR_JSON, 1);
        when(definitionMapper.selectById("fresh")).thenReturn(existing);
        when(runtimeService.listRuns("fresh", 1)).thenReturn(List.of());
        when(definitionMapper.selectList(any())).thenReturn(List.of());

        service.delete("fresh");

        org.mockito.Mockito.verify(definitionMapper).deleteById("fresh");
        assertThat(registry.get("fresh")).isNull(); // 写后快照已重建
    }

    @Test
    void setEnabledZeroRemovesFromSnapshot() {
        when(definitionMapper.selectById("demo-linear")).thenReturn(row("demo-linear", LINEAR_JSON, 1));
        when(definitionMapper.selectList(any())).thenReturn(List.of());

        service.setEnabled("demo-linear", 0);

        assertThat(registry.get("demo-linear")).isNull(); // 禁用后快照不再含该定义
    }

    @Test
    void deleteUnknownIdThrows404() {
        when(definitionMapper.selectById("nope")).thenReturn(null);
        assertThatThrownBy(() -> service.delete("nope"))
                .isInstanceOf(com.gewu.common.BizException.class)
                .hasMessageContaining("不存在");
    }
}
