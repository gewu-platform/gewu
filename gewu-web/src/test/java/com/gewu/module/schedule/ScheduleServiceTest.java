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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
        // R6/T6.1：CAS 抢占默认成功（单实例语义回归）；抢占失败用例单独 stub 覆盖
        org.mockito.Mockito.when(mapper.update(any(), any())).thenReturn(1);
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
        when(execution.execute(eq(due), anyString())).thenReturn("run-1");

        int triggered = service.tick(NOW);

        assertThat(triggered).isEqualTo(1);
        verify(execution).execute(eq(due), anyString());
        // R6/T6.1：next_run_at 由 CAS 抢占写定（update eq 旧值 set 新值）；updateById 仅回写 last_run_at
        verify(mapper).update(any(), any());
        ArgumentCaptor<ScheduleEntity> captor = ArgumentCaptor.forClass(ScheduleEntity.class);
        verify(mapper).updateById(captor.capture());
        ScheduleEntity patch = captor.getValue();
        assertThat(patch.getId()).isEqualTo(1L);
        assertThat(patch.getLastRunAt()).isEqualTo(NOW);
        assertThat(patch.getNextRunAt()).isNull();
    }

    @Test
    void 到期触发_工作流失败仍重算nextRunAt推进下一轮() {
        // 执行留档 failed 由 executionService 内部消化（返回 runId 不抛出），调度器照常推进；
        // V2.12.1 T4：retry-max 默认 0=关闭重试，单次执行失败仅留档告警（重试语义见专项用例）
        ScheduleEntity due = schedule(2L, "0 * * * * *", null, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-x");
        due.setNextRunAt(NOW.minusSeconds(1));
        when(mapper.selectList(any())).thenReturn(List.of(due));
        when(execution.execute(eq(due), anyString())).thenReturn("run-2");
        when(execution.isTriggerFailed("run-2")).thenReturn(true);

        assertThat(service.tick(NOW)).isEqualTo(1);
        // R6/T6.1：CAS 抢占写 next_run_at（失败也推进——execution 内部消化 failed，调度器照常抢占）；
        // updateById 仅回写 last_run_at
        verify(mapper).update(any(), any());
        ArgumentCaptor<ScheduleEntity> captor = ArgumentCaptor.forClass(ScheduleEntity.class);
        verify(mapper).updateById(captor.capture());
        assertThat(captor.getValue().getNextRunAt()).isNull();
    }

    @Test
    void 多实例抢占失败_不触发执行_R6T6_1() {
        ScheduleEntity due = schedule(3L, null, 60L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-claim");
        due.setNextRunAt(NOW.minusSeconds(5));
        when(mapper.selectList(any())).thenReturn(List.of(due));
        // 另一实例已 CAS 成功：本实例 update 影响行数 0 → 跳过触发
        when(mapper.update(any(), any())).thenReturn(0);

        assertThat(service.tick(NOW)).isEqualTo(0);
        verify(execution, never()).execute(any(), anyString());
    }

    @Test
    void CAS异常_回退旧语义照常触发_R6T6_1() {
        ScheduleEntity due = schedule(4L, null, 60L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-cas-err");
        due.setNextRunAt(NOW.minusSeconds(5));
        when(mapper.selectList(any())).thenReturn(List.of(due));
        when(mapper.update(any(), any())).thenThrow(new RuntimeException("db blip"));
        when(execution.execute(eq(due), anyString())).thenReturn("run-4");

        assertThat(service.tick(NOW)).isEqualTo(1);
        verify(execution).execute(eq(due), anyString());
    }

    // ==================== 3. 失败隔离 ====================

    @Test
    void 失败隔离_单任务异常不阻断其余任务与主循环() {
        ScheduleEntity broken = schedule(1L, null, 60L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-broken");
        broken.setNextRunAt(NOW.minusSeconds(3));
        ScheduleEntity healthy = schedule(2L, null, 300L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-ok");
        healthy.setNextRunAt(NOW.minusSeconds(3));
        when(mapper.selectList(any())).thenReturn(List.of(broken, healthy));
        when(execution.execute(eq(broken), anyString())).thenThrow(new RuntimeException("boom"));
        when(execution.execute(eq(healthy), anyString())).thenReturn("run-2");

        // 不抛出：主循环吞掉单任务异常，healthy 仍被触发；
        // V2.12.1 T4：broken 的异常被 executeWithRetry 吸收（未受理不重试），同样计为已触发
        int triggered = service.tick(NOW);

        assertThat(triggered).isEqualTo(2);
        verify(execution).execute(eq(broken), anyString());
        verify(execution).execute(eq(healthy), anyString());
        // broken 未受理（异常）不重试：仅 1 次
        verify(execution, times(1)).execute(eq(broken), anyString());
        // 两个任务都回写推进（broken 虽未受理，回写 last_run_at/next_run_at 避免重复扫描——
        // V2.12.1 起重复投递由幂等键去重）
        ArgumentCaptor<ScheduleEntity> captor = ArgumentCaptor.forClass(ScheduleEntity.class);
        verify(mapper, times(2)).updateById(captor.capture());
        assertThat(captor.getAllValues()).extracting(ScheduleEntity::getId)
                .containsExactlyInAnyOrder(1L, 2L);
    }

    @Test
    void 失败隔离_主循环轮询异常不外抛() {
        when(mapper.selectList(any())).thenThrow(new RuntimeException("db down"));
        // tickSafely 必须吞掉扫描异常，否则守护线程静默终止后续轮询
        org.assertj.core.api.Assertions.assertThatCode(() -> service.tickSafely())
                .doesNotThrowAnyException();
        verify(execution, never()).execute(any(), any());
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

    // ==================== 5. V2.12.1 T2/T4：幂等键与触发重试 ====================

    @Test
    void 幂等键_确定性_scheduleId加scheduledTick毫秒() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        LocalDateTime tick = LocalDateTime.of(2026, 11, 30, 10, 30, 0);
        long expectedMs = tick.atZone(zone).toInstant().toEpochMilli();

        // 确定性键：schedule:{id}:{scheduledTick 毫秒}
        assertThat(ScheduleService.idempotencyKey(7L, tick, zone))
                .isEqualTo("schedule:7:" + expectedMs);
        // 同 tick 同键（重复投递去重的根基）、不同 tick/不同 id 不同键
        assertThat(ScheduleService.idempotencyKey(7L, tick, zone))
                .isEqualTo(ScheduleService.idempotencyKey(7L, tick, zone));
        assertThat(ScheduleService.idempotencyKey(7L, tick.plusSeconds(10), zone))
                .isNotEqualTo(ScheduleService.idempotencyKey(7L, tick, zone));
        assertThat(ScheduleService.idempotencyKey(8L, tick, zone))
                .isNotEqualTo(ScheduleService.idempotencyKey(7L, tick, zone));
        // next_run_at 缺失：回退 unknown 占位（不撞唯一索引）
        assertThat(ScheduleService.idempotencyKey(7L, null, zone)).isEqualTo("schedule:7:unknown");
    }

    @Test
    void 触发失败_按指数退避重试且重试幂等键加attempt后缀() {
        ScheduleEntity due = schedule(3L, null, 60L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-r");
        due.setNextRunAt(NOW.minusSeconds(5));
        when(mapper.selectList(any())).thenReturn(List.of(due));
        when(execution.execute(eq(due), anyString())).thenReturn("run-f");
        when(execution.isTriggerFailed("run-f")).thenReturn(true);
        List<Long> backoffs = new java.util.ArrayList<>();
        service.backoffSleeper = backoffs::add;
        service.scheduleRetryMax = 2;
        service.scheduleRetryBackoffMs = 100;

        service.tick(NOW);

        // 首轮 + 2 次重试 = 3 次触发
        verify(execution, times(3)).execute(eq(due), anyString());
        // 首轮确定性幂等键；重试键加 :attempt-N 后缀
        String baseKey = ScheduleService.idempotencyKey(3L, NOW.minusSeconds(5), ZoneId.systemDefault());
        verify(execution).execute(eq(due), eq(baseKey));
        verify(execution).execute(eq(due), eq(baseKey + ":attempt-1"));
        verify(execution).execute(eq(due), eq(baseKey + ":attempt-2"));
        // 指数退避：100ms → 200ms
        assertThat(backoffs).containsExactly(100L, 200L);
    }

    @Test
    void 触发重试_成功即停止不再继续重试() {
        ScheduleEntity due = schedule(4L, null, 60L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-s");
        due.setNextRunAt(NOW.minusSeconds(5));
        when(mapper.selectList(any())).thenReturn(List.of(due));
        // 首轮失败、第 1 次重试成功
        when(execution.execute(eq(due), anyString())).thenReturn("run-a", "run-b");
        when(execution.isTriggerFailed("run-a")).thenReturn(true);
        when(execution.isTriggerFailed("run-b")).thenReturn(false);
        service.backoffSleeper = ms -> { };
        service.scheduleRetryMax = 3;
        service.scheduleRetryBackoffMs = 10;

        service.tick(NOW);

        // 重试成功即停：不再发起 attempt-2/3
        verify(execution, times(2)).execute(eq(due), anyString());
        verify(execution).execute(eq(due), contains(":attempt-1"));
        verify(execution, never()).execute(eq(due), contains(":attempt-2"));
        // 回写照常推进
        verify(mapper).updateById(any(ScheduleEntity.class));
    }

    @Test
    void 重试默认关闭_失败也只执行一次且零退避() {
        ScheduleEntity due = schedule(5L, null, 60L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-d");
        due.setNextRunAt(NOW.minusSeconds(5));
        when(mapper.selectList(any())).thenReturn(List.of(due));
        when(execution.execute(eq(due), anyString())).thenReturn("run-x");
        when(execution.isTriggerFailed("run-x")).thenReturn(true);
        List<Long> backoffs = new java.util.ArrayList<>();
        service.backoffSleeper = backoffs::add;
        // 不设 scheduleRetryMax：字段默认 0=关闭（与既有单次触发行为零差异）

        service.tick(NOW);

        verify(execution, times(1)).execute(eq(due), anyString());
        assertThat(backoffs).isEmpty();
        // 失败仍回写推进下一轮（既有语义）
        verify(mapper).updateById(any(ScheduleEntity.class));
    }

    @Test
    void 未受理_runId为null_不重试直接返回() {
        ScheduleEntity due = schedule(6L, null, 60L, ScheduleExecutionService.TYPE_WORKFLOW_RUN, "wf-n");
        due.setNextRunAt(NOW.minusSeconds(5));
        when(mapper.selectList(any())).thenReturn(List.of(due));
        when(execution.execute(eq(due), anyString())).thenReturn(null);
        service.scheduleRetryMax = 2;
        service.scheduleRetryBackoffMs = 10;

        service.tick(NOW);

        // 未受理（未留档）重试无法改善：仅 1 次，不进入重试
        verify(execution, times(1)).execute(eq(due), anyString());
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
