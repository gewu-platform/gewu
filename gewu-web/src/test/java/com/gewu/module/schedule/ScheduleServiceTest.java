package com.gewu.module.schedule.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.gewu.module.schedule.entity.ScheduleEntity;
import com.gewu.module.schedule.mapper.ScheduleMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R2 T2.1 调度器测试（纯逻辑，Mockito 模拟 Mapper/执行器）。
 *
 * <p>覆盖四类核心语义：cron/间隔解析与下一触发点计算、到期触发执行、
 * 单任务失败隔离（主循环不受阻断）、服务重启恢复重算 next_run_at。</p>
 */
class ScheduleServiceTest {

    private static final LocalDateTime NOW =
            LocalDateTime.of(2026, 11, 30, 10, 30, 0);

    private ScheduleMapper mapper;
    private ScheduleExecutionService execution;
    private ScheduleService service;

    @BeforeAll
    static void initTableInfo() {
        // LambdaQueryWrapper/updateById 依赖 MP TableInfo 缓存，纯单测需手工初始化（对齐 TaskRuntimeServiceTest）
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ScheduleEntity.class);
    }

    @BeforeEach
    void setUp() {
        mapper = mock(ScheduleMapper.class);
        execution = mock(ScheduleExecutionService.class);
        ScheduledExecutorService noop = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r));
        noop.shutdownNow();
        service = new ScheduleService(mapper, execution, noop, ZoneId.systemDefault());
    }

    // ==================== 1. cron 解析 / 下一触发点计算 ====================

    @Test
    void cron解析_下一触发点取表达式后最近匹配() {
        // 6 位秒开头：每天 03:00；基线 10:30 → 下一个匹配是次日 03:00
        LocalDateTime next = ScheduleService.computeNextRun("0 0 3 * * *", null, NOW);
        assertThat(next).isEqualTo(LocalDateTime.of(2026, 11, 30, 10, 30, 0).toLocalDate().plusDays(1).atTime(3, 0));

        // 每分钟第 0 秒：基线 10:30:15 → 10:31:00
        LocalDateTime nextMinute = ScheduleService.computeNextRun("0 * * * * *", null,
                LocalDateTime.of(2026, 11, 30, 10, 30, 15));
        assertThat(nextMinute).isEqualTo(LocalDateTime.of(2026, 11, 30, 10, 31, 0));
    }

    @Test
    void 时间配置校验_二选一与非法值拒绝() {
        // 间隔型：base + intervalSeconds
        assertThat(ScheduleService.computeNextRun(null, 90L, NOW))
                .isEqualTo(NOW.plusSeconds(90));

        // 两者皆无 / 皆有 → 非法
        assertThatThrownBy(() -> ScheduleService.computeNextRun(null, null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ScheduleService.computeNextRun("0 * * * * *", 60L, NOW))
                .isInstanceOf(IllegalArgumentException.class);

        // cron 语法错误 / interval 非正数 → 拒绝
        assertThatThrownBy(() -> ScheduleService.computeNextRun("not a cron", null, NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cron 表达式非法");
        assertThatThrownBy(() -> ScheduleService.computeNextRun(null, 0L, NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ==================== 2. 到期触发执行 ====================

    @Test
    void 到期触发_执行并回写lastRunAt与重算nextRunAt() {
        ScheduleEntity due = schedule(1L, null, 60L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-1");
        due.setNextRunAt(NOW.minusSeconds(5));
        when(mapper.selectList(any())).thenReturn(List.of(due));
        when(execution.execute(due)).thenReturn("run-1");

        int triggered = service.tick(NOW);

        assertThat(triggered).isEqualTo(1);
        verify(execution).execute(due);
        ArgumentCaptor<ScheduleEntity> captor = ArgumentCaptor.forClass(ScheduleEntity.class);
        verify(mapper).updateById(captor.capture());
        ScheduleEntity patch = captor.getValue();
        assertThat(patch.getId()).isEqualTo(1L);
        assertThat(patch.getLastRunAt()).isEqualTo(NOW);
        // 间隔 60s：next = max(now, 原 next_run_at) + 60 = NOW + 60（慢轮询不快进）
        assertThat(patch.getNextRunAt()).isEqualTo(NOW.plusSeconds(60));
    }

    @Test
    void 到期触发_工作流失败仍重算nextRunAt推进下一轮() {
        // 执行留档 failed 由 executionService 内部消化（返回 runId 不抛出），调度器照常推进
        ScheduleEntity due = schedule(2L, "0 * * * * *", null, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-x");
        due.setNextRunAt(NOW.minusSeconds(1));
        when(mapper.selectList(any())).thenReturn(List.of(due));
        when(execution.execute(due)).thenReturn("run-2");

        assertThat(service.tick(NOW)).isEqualTo(1);
        ArgumentCaptor<ScheduleEntity> captor = ArgumentCaptor.forClass(ScheduleEntity.class);
        verify(mapper).updateById(captor.capture());
        assertThat(captor.getValue().getNextRunAt()).isAfter(NOW);
    }

    // ==================== 3. 失败隔离 ====================

    @Test
    void 失败隔离_单任务异常不阻断其余任务与主循环() {
        ScheduleEntity broken = schedule(1L, null, 60L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-broken");
        broken.setNextRunAt(NOW.minusSeconds(3));
        ScheduleEntity healthy = schedule(2L, null, 300L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-ok");
        healthy.setNextRunAt(NOW.minusSeconds(3));
        when(mapper.selectList(any())).thenReturn(List.of(broken, healthy));
        when(execution.execute(broken)).thenThrow(new RuntimeException("boom"));
        when(execution.execute(healthy)).thenReturn("run-2");

        // 不抛出：主循环吞掉单任务异常，healthy 仍被触发
        int triggered = service.tick(NOW);

        assertThat(triggered).isEqualTo(1);
        verify(execution).execute(broken);
        verify(execution).execute(healthy);
        // 仅 healthy 完成触发并回写推进
        ArgumentCaptor<ScheduleEntity> captor = ArgumentCaptor.forClass(ScheduleEntity.class);
        verify(mapper).updateById(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(2L);
    }

    @Test
    void 失败隔离_主循环轮询异常不外抛() {
        when(mapper.selectList(any())).thenThrow(new RuntimeException("db down"));
        // tickSafely 必须吞掉扫描异常，否则守护线程静默终止后续轮询
        org.assertj.core.api.Assertions.assertThatCode(() -> service.tickSafely())
                .doesNotThrowAnyException();
        verify(execution, never()).execute(any());
    }

    // ==================== 4. 重启恢复重算 ====================

    @Test
    void 重启恢复_enabled行重算nextRunAt且错过窗口不补跑() {
        ScheduleEntity cronRow = schedule(1L, "0 0 3 * * *", null,
                ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-a");
        cronRow.setNextRunAt(NOW.minusHours(2)); // 停机期间错过的触发点
        ScheduleEntity intervalRow = schedule(2L, null, 600L,
                ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-b");
        intervalRow.setNextRunAt(NOW.minusMinutes(30));
        when(mapper.selectList(any())).thenReturn(List.of(cronRow, intervalRow));

        int recalculated = service.recalculateNextRunOnStartup(NOW);

        assertThat(recalculated).isEqualTo(2);
        ArgumentCaptor<ScheduleEntity> captor = ArgumentCaptor.forClass(ScheduleEntity.class);
        verify(mapper, org.mockito.Mockito.times(2)).updateById(captor.capture());
        List<ScheduleEntity> patches = captor.getAllValues();
        // cron 型：错过的不补跑，从当前时间向后取下一个 03:00
        assertThat(patches.get(0).getNextRunAt())
                .isEqualTo(NOW.toLocalDate().plusDays(1).atTime(3, 0));
        // interval 型：now + interval
        assertThat(patches.get(1).getNextRunAt()).isEqualTo(NOW.plusSeconds(600));
    }

    @Test
    void 重启恢复_单行重算失败不阻断其余行() {
        ScheduleEntity broken = schedule(1L, "bad cron", null,
                ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-x");
        ScheduleEntity healthy = schedule(2L, null, 60L,
                ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-y");
        when(mapper.selectList(any())).thenReturn(List.of(broken, healthy));

        int recalculated = service.recalculateNextRunOnStartup(NOW);

        // 仅 healthy 重算成功；broken 单行告警跳过，不阻断启动
        assertThat(recalculated).isEqualTo(1);
        ArgumentCaptor<ScheduleEntity> captor = ArgumentCaptor.forClass(ScheduleEntity.class);
        verify(mapper).updateById(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(2L);
    }

    // ==================== fixture ====================

    private static ScheduleEntity schedule(Long id, String cron, Long intervalSeconds,
                                           String payloadType, String payloadRef) {
        ScheduleEntity row = new ScheduleEntity();
        row.setId(id);
        row.setName("schedule-" + id);
        row.setCron(cron);
        row.setIntervalSeconds(intervalSeconds);
        row.setPayloadType(payloadType);
        row.setPayloadRef(payloadRef);
        row.setEnabled(1);
        return row;
    }
}
