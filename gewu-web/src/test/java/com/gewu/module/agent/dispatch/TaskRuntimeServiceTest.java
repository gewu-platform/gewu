package com.gewu.module.agent.dispatch;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.gewu.module.agent.entity.TaskRuntimeEntity;
import com.gewu.module.agent.mapper.TaskRuntimeMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R1 T1.1/T1.4：task_runtime 状态机与孤儿恢复测试（纯逻辑，Mockito 模拟 Mapper）。
 *
 * <p>覆盖：受理登记默认 queued、queued→running→completed 全链路留档（含结果摘要/耗时）、
 * 终态不可再迁移、未知 runId 拒绝迁移、重启恢复 running 孤儿统一标记 failed('server restart')。</p>
 */
class TaskRuntimeServiceTest {

    private TaskRuntimeMapper mapper;
    private TaskRuntimeService service;

    @BeforeAll
    static void initTableInfo() {
        // LambdaUpdateWrapper 依赖 MP TableInfo 缓存，纯单测需手工初始化（幂等）
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                TaskRuntimeEntity.class);
    }

    @BeforeEach
    void setUp() {
        mapper = mock(TaskRuntimeMapper.class);
        service = new TaskRuntimeService(mapper);
    }

    @Test
    void 受理登记_默认queued并携带类型与摘要() {
        when(mapper.insert(any(TaskRuntimeEntity.class))).thenReturn(1);

        boolean ok = service.recordQueued("run-1", null, "worker-a", "session-1", "任务载荷");

        assertThat(ok).isTrue();
        org.mockito.ArgumentCaptor<TaskRuntimeEntity> captor =
                org.mockito.ArgumentCaptor.forClass(TaskRuntimeEntity.class);
        verify(mapper).insert(captor.capture());
        TaskRuntimeEntity row = captor.getValue();
        assertThat(row.getRunId()).isEqualTo("run-1");
        assertThat(row.getTaskType()).isEqualTo(TaskRuntimeService.TYPE_SUBAGENT);
        assertThat(row.getStatus()).isEqualTo(TaskRuntimeService.STATUS_QUEUED);
        assertThat(row.getWorkerAgentId()).isEqualTo("worker-a");
        assertThat(row.getParentSessionId()).isEqualTo("session-1");
        assertThat(row.getPayloadDigest()).isEqualTo("任务载荷");
    }

    @Test
    void 状态机_queued_running_completed_全链路留档() {
        LocalDateTime now = LocalDateTime.now();
        when(mapper.update(any(), any())).thenReturn(1);

        assertThat(service.transitionToRunning("run-1", now)).isTrue();
        assertThat(service.markCompleted("run-1", "结果摘要", 100L)).isTrue();

        verify(mapper, times(2)).update(any(), any());
    }

    @Test
    void 状态机_终态与未知runId拒绝迁移() {
        // 未知 runId：update 命中 0 行 → false
        when(mapper.update(any(), any())).thenReturn(0);
        assertThat(service.markRunning("unknown")).isFalse();
        assertThat(service.markFailed("unknown", "x", null)).isFalse();
        verify(mapper, times(2)).update(any(), any());
    }

    @Test
    void 孤儿恢复_running孤儿统一标记failed_server_restart() {
        LocalDateTime endedAt = LocalDateTime.now();
        when(mapper.update(any(), any())).thenReturn(3);

        int n = service.recoverOrphans(TaskRuntimeRecovery.RESTART_ERROR_MSG, endedAt);

        assertThat(n).isEqualTo(3);
        verify(mapper).update(any(), any());
        verifyNoMoreInteractions(mapper);
    }

    @Test
    void 认领查询_按runId查单行_未知返回null() {
        TaskRuntimeEntity row = new TaskRuntimeEntity();
        row.setRunId("run-2");
        row.setStatus(TaskRuntimeService.STATUS_COMPLETED);
        when(mapper.selectOne(any())).thenReturn(row);
        when(mapper.selectList(any())).thenReturn(List.of(row));

        assertThat(service.getByRunId("run-2")).isSameAs(row);
        assertThat(service.getByRunId("")).isNull();
        assertThat(service.getByRunId(null)).isNull();
        assertThat(service.listRunning()).hasSize(1);
    }

    @Test
    void 摘要超长截断至2000() {
        when(mapper.insert(any(TaskRuntimeEntity.class))).thenReturn(1);
        String longTask = "字".repeat(3000);

        service.recordQueued("run-3", null, "w", null, longTask);

        org.mockito.ArgumentCaptor<TaskRuntimeEntity> captor =
                org.mockito.ArgumentCaptor.forClass(TaskRuntimeEntity.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getPayloadDigest()).hasSize(2000);
    }

    // ==================== V2.12.1 T1：幂等键受理 ====================

    @Test
    void 幂等键_首次受理_落库并携带幂等键返回入参runId() {
        when(mapper.insert(any(TaskRuntimeEntity.class))).thenReturn(1);

        String effective = service.recordQueued("run-9", "workflow", null, "schedule:1",
                "workflow:wf-1", "schedule:1:1732953000000");

        assertThat(effective).isEqualTo("run-9");
        org.mockito.ArgumentCaptor<TaskRuntimeEntity> captor =
                org.mockito.ArgumentCaptor.forClass(TaskRuntimeEntity.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getIdempotencyKey()).isEqualTo("schedule:1:1732953000000");
    }

    @Test
    void 幂等键_重复受理_返回既有行runId而非新建() {
        // 唯一索引冲突 → 按幂等键查回既有行 → 返回既有 runId（调用方必须停止执行）
        when(mapper.insert(any(TaskRuntimeEntity.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("uk_task_runtime_idempotency"));
        TaskRuntimeEntity existing = new TaskRuntimeEntity();
        existing.setRunId("run-existing");
        when(mapper.selectOne(any())).thenReturn(existing);

        String effective = service.recordQueued("run-new", "workflow", null, "schedule:1",
                "workflow:wf-1", "schedule:1:1732953000000");

        assertThat(effective).isEqualTo("run-existing");
    }

    @Test
    void 幂等键_冲突但既有行查不到_按落库失败返回null() {
        when(mapper.insert(any(TaskRuntimeEntity.class)))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("uk_task_runtime_idempotency"));
        when(mapper.selectOne(any())).thenReturn(null);

        assertThat(service.recordQueued("run-new", "workflow", null, "o",
                "d", "schedule:1:1")).isNull();
    }

    @Test
    void 幂等键为null_行为与既有受理完全一致() {
        // 6 参重载 null 键：落库成功同 5 参；落库失败同样仅告警不阻断（返回 null）
        when(mapper.insert(any(TaskRuntimeEntity.class))).thenReturn(1);
        assertThat(service.recordQueued("run-a", null, "w", "s", "t", null)).isEqualTo("run-a");
        org.mockito.ArgumentCaptor<TaskRuntimeEntity> captor =
                org.mockito.ArgumentCaptor.forClass(TaskRuntimeEntity.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getIdempotencyKey()).isNull();

        when(mapper.insert(any(TaskRuntimeEntity.class))).thenThrow(new RuntimeException("db down"));
        assertThat(service.recordQueued("run-b", null, "w", "s", "t", null)).isNull();
    }

    @Test
    void 幂等键超长截断至128() {
        when(mapper.insert(any(TaskRuntimeEntity.class))).thenReturn(1);
        String longKey = "k".repeat(200);

        service.recordQueued("run-c", null, "w", null, "t", longKey);

        org.mockito.ArgumentCaptor<TaskRuntimeEntity> captor =
                org.mockito.ArgumentCaptor.forClass(TaskRuntimeEntity.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getIdempotencyKey()).hasSize(128);
    }
}
