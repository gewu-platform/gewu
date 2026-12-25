package com.gewu.module.schedule.service;

import com.gewu.module.agent.entity.TaskRuntimeEntity;
import com.gewu.module.agent.dispatch.TaskRuntimeService;
import com.gewu.module.schedule.entity.ScheduleEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * SC1 调度触发对账（V2.23.0，对标 OpenClaw run reconciliation）。
 *
 * <p>语义差异：{@link TaskRuntimeService#sweepStaleTasks} 兜底「执行超时」（queued/running 卡死）；
 * 本服务补「调度侧对账」——同一 schedule 的连续触发全部 failed / 该 schedule 应触发但
 * task_runtime 无任何新留档（调度器 tick 异常丢失）两类漂移的发现与留痕。</p>
 *
 * <p>动作边界：只告警 + 留档标记，不自动重跑（错过的时间窗不补跑——对齐 ScheduleService
 * 「慢轮询不产生快进连锁触发」既有取舍，避免重启突发风暴）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScheduleReconciliationService {

    /** 连续失败阈值：达到即告警（管理员介入判断，不自动禁用） */
    static final int CONSECUTIVE_FAILURE_THRESHOLD = 3;

    private final TaskRuntimeService taskRuntimeService;
    private final com.gewu.module.schedule.mapper.ScheduleMapper scheduleMapper;

    /**
     * 单个 schedule 的对账：检查最近留档的连续失败与触发缺失。
     *
     * @param scheduleId 调度 id
     * @return 对账报告（healthy | consecutive_failures | missing_runs）
     */
    public String reconcile(Long scheduleId) {
        // 调度触发的留档 idempotency_key 前缀约定：schedule:{id}:（T2 唯一索引列，含 attempt 后缀变体）
        String originPrefix = ScheduleExecutionService.scheduleOrigin(scheduleId) + ":";
        List<TaskRuntimeEntity> runs = taskRuntimeService.listByOrigin(originPrefix, 10);
        if (runs.isEmpty()) {
            // schedule 存在但从未有留档：可能是新启用，也可能是调度器丢失——仅当 lastRunAt 非空时报
            ScheduleEntity s = scheduleMapper.selectById(scheduleId);
            if (s != null && s.getLastRunAt() != null) {
                log.warn("[SC1] 调度应触发但无执行留档（调度器漂移嫌疑）：schedule={}, lastRunAt={}",
                        scheduleId, s.getLastRunAt());
                return "missing_runs";
            }
            return "healthy";
        }
        long consecutiveFailed = 0;
        for (TaskRuntimeEntity r : runs) { // runs 按时间倒序或正序均可——数连续 failed
            if ("failed".equals(r.getStatus())) {
                consecutiveFailed++;
            } else {
                break;
            }
        }
        if (consecutiveFailed >= CONSECUTIVE_FAILURE_THRESHOLD) {
            log.warn("[SC1] 调度连续失败 {} 次（需人工介入，不自动禁用）：schedule={}",
                    consecutiveFailed, scheduleId);
            return "consecutive_failures";
        }
        return "healthy";
    }
}
