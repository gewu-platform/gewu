package com.gewu.module.schedule.service;

import com.gewu.module.agent.dispatch.TaskRuntimeService;
import com.gewu.module.agent.entity.TaskRuntimeEntity;
import com.gewu.module.schedule.entity.ScheduleEntity;
import com.gewu.module.schedule.mapper.ScheduleMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * SC1 对账单测（V2.23.0）：连续失败告警、触发缺失漂移、健康态。
 */
@ExtendWith(MockitoExtension.class)
class ScheduleReconciliationServiceTest {

    @Mock
    private TaskRuntimeService taskRuntimeService;
    @Mock
    private ScheduleMapper scheduleMapper;

    @InjectMocks
    private ScheduleReconciliationService service;

    private TaskRuntimeEntity run(String status) {
        TaskRuntimeEntity e = new TaskRuntimeEntity();
        e.setStatus(status);
        return e;
    }

    @Test
    void consecutiveFailuresWarned() {
        when(taskRuntimeService.listByOrigin(anyString(), anyInt())).thenReturn(List.of(
                run("failed"), run("failed"), run("failed")));
        assertThat(service.reconcile(1L)).isEqualTo("consecutive_failures");
    }

    @Test
    void twoFailuresStillHealthy() {
        when(taskRuntimeService.listByOrigin(anyString(), anyInt())).thenReturn(List.of(
                run("failed"), run("failed"), run("completed")));
        assertThat(service.reconcile(1L)).isEqualTo("healthy");
    }

    @Test
    void missingRunsDetected() {
        when(taskRuntimeService.listByOrigin(anyString(), anyInt())).thenReturn(List.of());
        ScheduleEntity s = new ScheduleEntity();
        s.setLastRunAt(java.time.LocalDateTime.now());
        when(scheduleMapper.selectById(1L)).thenReturn(s);
        assertThat(service.reconcile(1L)).isEqualTo("missing_runs");
    }

    @Test
    void neverRunScheduleIsHealthy() {
        when(taskRuntimeService.listByOrigin(anyString(), anyInt())).thenReturn(List.of());
        ScheduleEntity s = new ScheduleEntity();
        when(scheduleMapper.selectById(1L)).thenReturn(s);
        assertThat(service.reconcile(1L)).isEqualTo("healthy");
    }
}
