package com.gewu.module.agent.dispatch;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * V2.11.0 R1 T1.4：重启恢复——应用启动监听器。
 *
 * <p>应用就绪后扫描 task_runtime 中 running 状态孤儿任务（上一实例遗留：
 * 异步派发执行中进程退出/被杀），统一标记 failed + errorMsg='server restart'。
 * 父 Agent 随后可用 task_status(runId) 查到终态，不会永久悬挂在 running。</p>
 *
 * <p>取舍记录（V2.11.0-PLAN R1）：简版恢复——不做断点续跑（完整恢复列为候选）。
 * 时机对齐 ToolRegistry.autoScanRegister（ApplicationReadyEvent，Bean 全就绪后执行）。
 * 注意：仅处理 running 孤儿（规划明确范围）；queued 行在正常受理流程中存续时间极短
 * （提交线程池前落库、入池即被取走），重启瞬间残留的 queued 行按既定取舍不迁移。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskRuntimeRecovery {

    /** T1.4 规划固定的失败标记文案 */
    public static final String RESTART_ERROR_MSG = "server restart";

    private final TaskRuntimeService taskRuntimeService;

    /** P1/mid-04：执行超时配置（与 AsyncTaskDispatcher 同源；0=关闭，巡检随之不启用） */
    @org.springframework.beans.factory.annotation.Value("${gewu.task.exec-timeout-ms:600000}")
    private long execTimeoutMs;

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOrphansOnStartup() {
        try {
            int recovered = taskRuntimeService.recoverOrphansOnStartup();
            if (recovered > 0) {
                log.warn("[TaskRuntime] T1.4 重启恢复完成：{} 个孤儿任务标记 failed（{}）",
                        recovered, RESTART_ERROR_MSG);
            }
        } catch (Exception e) {
            // 恢复失败不阻断应用启动（task_runtime 为旁路留档，可人工修正）
            log.error("[TaskRuntime] 重启恢复执行失败（不阻断启动）：{}", e.getMessage(), e);
        }
    }

    /**
     * P1/mid-04：运行期周期巡检（每 5 分钟）——一次性看门狗的兜底。
     * 覆盖两类盲区：长时间 queued（积压后开始执行即脱离看门狗）与
     * running 超过 2×超时窗口（看门狗调度异常丢失时兜底）。
     */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 300_000L, initialDelay = 300_000L)
    public void sweepStaleTasks() {
        try {
            taskRuntimeService.sweepStaleTasks(execTimeoutMs);
        } catch (Exception e) {
            log.warn("[TaskRuntime] 周期巡检异常（不影响主流程）：{}", e.getMessage());
        }
    }
}
