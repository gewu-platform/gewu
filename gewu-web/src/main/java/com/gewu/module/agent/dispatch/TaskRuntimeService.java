package com.gewu.module.agent.dispatch;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.gewu.module.agent.entity.TaskRuntimeEntity;
import com.gewu.module.agent.mapper.TaskRuntimeMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 通用任务运行时服务（V2.11.0 R1 T1.1/T1.4）。
 *
 * <p>职责：task_runtime 状态机迁移 + 认领查询 + 重启孤儿恢复。
 * 状态机：{@code queued → running → completed/failed}（终态不可再迁移；
 * cancelled 为 R2 调度器预留，本版本不产生）。</p>
 *
 * <p>设计约束：留档写入失败只告警不阻断派发主链路（旁路留档，对齐
 * workflow_runtime 的旁路失败不阻断语义）；调用方无需感知。</p>
 *
 * <p>包位置说明：本类落在 dispatch 包（tools 与 service 的解耦点）而非 service 包——
 * task_status/task_result 工具（tools 包）需查询本服务，而 service → tools 已是既有
 * 依赖方向，tools → service 会重建包级循环（同 SubAgentRunner 的解环逻辑）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskRuntimeService {

    public static final String TYPE_SUBAGENT = "subagent";
    public static final String TYPE_WORKFLOW = "workflow";

    public static final String STATUS_QUEUED = "queued";
    public static final String STATUS_RUNNING = "running";
    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_FAILED = "failed";
    public static final String STATUS_CANCELLED = "cancelled";

    /** 载荷/结果摘要截断长度（对齐 workflow_runtime_node.output_json 截断 2000 的既有约定） */
    public static final int DIGEST_MAX_CHARS = 2000;

    /** 幂等键最大长度（对齐列宽 VARCHAR(128)，V2.12.1 T1） */
    public static final int IDEMPOTENCY_KEY_MAX = 128;

    private final TaskRuntimeMapper taskRuntimeMapper;

    // ==================== 状态机迁移 ====================

    /**
     * 受理登记：异步派发时在提交线程池前落一行 queued。
     * 落库失败仅告警不抛出（旁路留档不得阻断派发主链路）。
     *
     * @return 是否落库成功（false = 表缺失/DB 异常，调用方继续执行只是无留档）
     */
    public boolean recordQueued(String runId, String taskType, String workerAgentId,
                                String parentSessionId, String payloadDigest) {
        // V2.12.1 T1：null 幂等键下 6 参重载与原实现行为等价（成功非 null/失败 null），映射回 boolean
        return recordQueued(runId, taskType, workerAgentId, parentSessionId, payloadDigest, null) != null;
    }

    /**
     * V2.12.1 T1：带幂等键的受理登记重载。
     *
     * <p>幂等语义：幂等键为 NULL 时与 5 参重载完全等价（零改变）；非 NULL 时命中
     * 唯一部分索引冲突（重复触发/多实例双跳）则<b>不新建</b>，改为返回已有行的 runId
     * ——调度器拿到的仍是一个有效 runId，只是本次触达未产生新任务。唯一索引冲突之外的
     * 落库失败仍仅告警不阻断派发主链路（旁路留档语义不变）。</p>
     *
     * <p>注意：DB 不可用时无法查既有行，返回 false（与既有失败语义一致）；
     * 调用方（调度触发）此时会视为受理失败走重试/留档路径。</p>
     *
     * @param idempotencyKey 幂等键（调度触发为 schedule:{id}:{tick毫秒}；null/blank = 无幂等保护）
     * @return 实际生效的 runId：新建受理返回入参 runId；幂等命中返回<b>既有行 runId</b>（调用方
     *         必须停止执行，去重语义）；落库失败/DB 异常返回 null（旁路：调用方可无幂等保护继续）
     */
    public String recordQueued(String runId, String taskType, String workerAgentId,
                               String parentSessionId, String payloadDigest, String idempotencyKey) {
        boolean hasKey = idempotencyKey != null && !idempotencyKey.isBlank();
        try {
            TaskRuntimeEntity e = new TaskRuntimeEntity();
            e.setRunId(runId);
            e.setTaskType(taskType == null || taskType.isBlank() ? TYPE_SUBAGENT : taskType);
            e.setStatus(STATUS_QUEUED);
            e.setWorkerAgentId(workerAgentId);
            e.setParentSessionId(parentSessionId);
            e.setPayloadDigest(truncate(payloadDigest));
            if (hasKey) {
                e.setIdempotencyKey(truncateKey(idempotencyKey));
            }
            try {
                taskRuntimeMapper.insert(e);
                return runId;
            } catch (Exception dup) {
                if (!hasKey) {
                    throw dup;
                }
                // 幂等命中：同一幂等键已受理过——不新建，返回既有行 runId（本次触达零副作用）
                TaskRuntimeEntity existing = taskRuntimeMapper.selectOne(
                        new LambdaQueryWrapper<TaskRuntimeEntity>()
                                .eq(TaskRuntimeEntity::getIdempotencyKey, truncateKey(idempotencyKey)));
                if (existing != null) {
                    log.info("[TaskRuntime] 幂等命中（返回既有行）：key={}, existingRunId={}, ignoredRunId={}",
                            truncateKey(idempotencyKey), existing.getRunId(), runId);
                    return existing.getRunId();
                }
                // 极端兜底：冲突但查不到既有行（DB 异常/索引异常），按落库失败处理
                throw dup;
            }
        } catch (Exception e) {
            log.warn("[TaskRuntime] 受理登记失败（不阻断派发）：runId={}, err={}", runId, e.getMessage());
            return null;
        }
    }

    /** 幂等键上限 128（对齐列宽 VARCHAR(128)） */
    private static String truncateKey(String key) {
        return key.length() <= IDEMPOTENCY_KEY_MAX ? key : key.substring(0, IDEMPOTENCY_KEY_MAX);
    }

    /**
     * queued → running（执行真正开始时调用；幂等：终态行不再迁移）。
     */
    public boolean markRunning(String runId) {
        return transitionToRunning(runId, LocalDateTime.now());
    }

    /** visible for testing：可注入时间 */
    boolean transitionToRunning(String runId, LocalDateTime now) {
        try {
            return taskRuntimeMapper.update(null, new LambdaUpdateWrapper<TaskRuntimeEntity>()
                    .eq(TaskRuntimeEntity::getRunId, runId)
                    .eq(TaskRuntimeEntity::getStatus, STATUS_QUEUED)
                    .set(TaskRuntimeEntity::getStatus, STATUS_RUNNING)
                    .set(TaskRuntimeEntity::getStartedAt, now)) > 0;
        } catch (Exception e) {
            log.warn("[TaskRuntime] running 迁移失败：runId={}, err={}", runId, e.getMessage());
            return false;
        }
    }

    /**
     * running → completed，写入结果摘要与耗时。
     */
    public boolean markCompleted(String runId, String resultDigest, Long durationMs) {
        try {
            return taskRuntimeMapper.update(null, new LambdaUpdateWrapper<TaskRuntimeEntity>()
                    .eq(TaskRuntimeEntity::getRunId, runId)
                    .eq(TaskRuntimeEntity::getStatus, STATUS_RUNNING)
                    .set(TaskRuntimeEntity::getStatus, STATUS_COMPLETED)
                    .set(TaskRuntimeEntity::getResultDigest, truncate(resultDigest))
                    .set(TaskRuntimeEntity::getEndedAt, LocalDateTime.now())
                    .set(durationMs != null, TaskRuntimeEntity::getDurationMs, durationMs)) > 0;
        } catch (Exception e) {
            log.warn("[TaskRuntime] completed 迁移失败：runId={}, err={}", runId, e.getMessage());
            return false;
        }
    }

    /**
     * running → failed，写入失败原因与耗时。
     */
    public boolean markFailed(String runId, String errorMsg, Long durationMs) {
        return markFailed(runId, errorMsg, durationMs, LocalDateTime.now());
    }

    /** visible for testing：可注入时间 */
    boolean markFailed(String runId, String errorMsg, Long durationMs, LocalDateTime endedAt) {
        try {
            return taskRuntimeMapper.update(null, new LambdaUpdateWrapper<TaskRuntimeEntity>()
                    .eq(TaskRuntimeEntity::getRunId, runId)
                    .eq(TaskRuntimeEntity::getStatus, STATUS_RUNNING)
                    .set(TaskRuntimeEntity::getStatus, STATUS_FAILED)
                    .set(TaskRuntimeEntity::getErrorMsg, truncate(errorMsg))
                    .set(TaskRuntimeEntity::getEndedAt, endedAt)
                    .set(durationMs != null, TaskRuntimeEntity::getDurationMs, durationMs)) > 0;
        } catch (Exception e) {
            log.warn("[TaskRuntime] failed 迁移失败：runId={}, err={}", runId, e.getMessage());
            return false;
        }
    }

    // ==================== T1.3 结果认领查询 ====================

    /** 按 runId 查单行（认领入口；不存在返回 null） */
    public TaskRuntimeEntity getByRunId(String runId) {
        if (runId == null || runId.isBlank()) {
            return null;
        }
        try {
            return taskRuntimeMapper.selectOne(new LambdaQueryWrapper<TaskRuntimeEntity>()
                    .eq(TaskRuntimeEntity::getRunId, runId));
        } catch (Exception e) {
            log.warn("[TaskRuntime] 认领查询失败：runId={}, err={}", runId, e.getMessage());
            return null;
        }
    }

    /**
     * 状态过滤查询（task_status 的 status 过滤；留档不可用时降级为 NOT_AVAILABLE 语义）。
     */
    /**
     * V2.23.0 SC1：按 payload 前缀查最近留档（调度触发对账用）。
     * 调度触发的留档 payload_digest 为「workflow:{ref}」或 agent 载荷摘要——
     * 以「来源调度 id」过滤走 idempotency_key 前缀（schedule:{id}:{tick} 约定，唯一索引列）。
     * 按时间倒序，limit 控制扫描窗口。
     */
    public List<TaskRuntimeEntity> listByOrigin(String originPrefix, int limit) {
        try {
            return taskRuntimeMapper.selectList(new LambdaQueryWrapper<TaskRuntimeEntity>()
                    .likeRight(TaskRuntimeEntity::getIdempotencyKey, originPrefix)
                    .orderByDesc(TaskRuntimeEntity::getId)
                    .last("LIMIT " + Math.max(1, Math.min(limit, 100))));
        } catch (Exception e) {
            log.warn("[TaskRuntime] origin 查询失败：origin={}, err={}", originPrefix, e.getMessage());
            return List.of();
        }
    }

    public List<TaskRuntimeEntity> listByStatus(String status) {
        try {
            return taskRuntimeMapper.selectList(new LambdaQueryWrapper<TaskRuntimeEntity>()
                    .eq(status != null && !status.isBlank(), TaskRuntimeEntity::getStatus, status)
                    .orderByDesc(TaskRuntimeEntity::getId)
                    .last("LIMIT 50"));
        } catch (Exception e) {
            log.warn("[TaskRuntime] 状态查询失败（降级为空）：status={}, err={}", status, e.getMessage());
            return List.of();
        }
    }

    /** running 状态全量行（T1.4 孤儿扫描源） */
    public List<TaskRuntimeEntity> listRunning() {
        try {
            return taskRuntimeMapper.selectList(new LambdaQueryWrapper<TaskRuntimeEntity>()
                    .eq(TaskRuntimeEntity::getStatus, STATUS_RUNNING));
        } catch (Exception e) {
            log.warn("[TaskRuntime] running 扫描失败：err={}", e.getMessage());
            return List.of();
        }
    }

    /**
     * 按受理来源（parent_session_id）查询最近执行留行，按 id 倒序限条。
     *
     * <p>V2.11.0 R2 T2.3 新增：调度触发历史查询入口——调度执行的受理来源约定为
     * {@code parent_session_id = 'schedule:{调度 id}'}（见 ScheduleExecutionService.scheduleOrigin）。
     * 只读查询，不改变既有状态机语义；留档不可用时降级为空列表。</p>
     *
     * @param parentSessionId 受理来源（调度场景为 schedule:{id}）
     * @param limit           返回条数上限（默认建议 20）
     */
    public List<TaskRuntimeEntity> listByParentSession(String parentSessionId, int limit) {
        if (parentSessionId == null || parentSessionId.isBlank()) {
            return List.of();
        }
        try {
            return taskRuntimeMapper.selectList(new LambdaQueryWrapper<TaskRuntimeEntity>()
                    .eq(TaskRuntimeEntity::getParentSessionId, parentSessionId)
                    .orderByDesc(TaskRuntimeEntity::getId)
                    .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
        } catch (Exception e) {
            log.warn("[TaskRuntime] 受理来源查询失败（降级为空）：parentSessionId={}, err={}",
                    parentSessionId, e.getMessage());
            return List.of();
        }
    }

    // ==================== T1.4 重启恢复 ====================

    /**
     * 重启恢复：扫描 running + queued 状态孤儿任务（应用实例启动前遗留）标记 failed + errorMsg='server restart'。
     *
     * <p>P1/mid-04 扩展：queued 行纳入恢复——原实现只处理 running，重启瞬间残留的 queued 行
     * 永久悬挂（原注释「入池即被取走」在重启窗口不成立）。幂等：仅迁移非终态行，重复调用无副作用。</p>
     *
     * @return 恢复（标记 failed）的行数
     */
    public int recoverOrphansOnStartup() {
        return recoverOrphans("server restart", LocalDateTime.now());
    }

    /** visible for testing：可注入错误文案与时间 */
    int recoverOrphans(String errorMsg, LocalDateTime endedAt) {
        try {
            int n = taskRuntimeMapper.update(null, new LambdaUpdateWrapper<TaskRuntimeEntity>()
                    .in(TaskRuntimeEntity::getStatus, STATUS_RUNNING, STATUS_QUEUED)
                    .set(TaskRuntimeEntity::getStatus, STATUS_FAILED)
                    .set(TaskRuntimeEntity::getErrorMsg, errorMsg)
                    .set(TaskRuntimeEntity::getEndedAt, endedAt));
            if (n > 0) {
                log.warn("[TaskRuntime] 重启恢复：{} 个孤儿任务已标记 failed（{}）", n, errorMsg);
            }
            return n;
        } catch (Exception e) {
            log.warn("[TaskRuntime] 重启恢复失败（不影响应用启动）：err={}", e.getMessage());
            return 0;
        }
    }

    /**
     * P1/mid-04：运行期周期巡检——兜底两类看门狗盲区。
     *
     * <p>① queued 超时：受理时注册的一次性看门狗若任务长时间排队（线程池积压），
     * 排队时长不计执行时长，开始执行后无人再看——巡检对 queued 超过 2×execTimeoutMs
     * 的行标记 failed（排队过久已无业务价值）。
     * ② running 超时兜底：一次性看门狗若因线程池调度异常丢失，巡检对 running 超过
     * 2×execTimeoutMs 的行标记 failed（双倍窗口避免与一次性看门狗竞争误标）。</p>
     *
     * @return 本次标记 failed 的行数（0=无异常行）
     */
    public int sweepStaleTasks(long execTimeoutMs) {
        if (execTimeoutMs <= 0) {
            return 0; // 看门狗关闭时巡检不启用（语义一致）
        }
        LocalDateTime threshold = LocalDateTime.now().minusNanos(execTimeoutMs * 2 * 1_000_000);
        try {
            int n = taskRuntimeMapper.update(null, new LambdaUpdateWrapper<TaskRuntimeEntity>()
                    .in(TaskRuntimeEntity::getStatus, STATUS_RUNNING, STATUS_QUEUED)
                    .lt(TaskRuntimeEntity::getCreateTime, threshold)
                    .set(TaskRuntimeEntity::getStatus, STATUS_FAILED)
                    .set(TaskRuntimeEntity::getErrorMsg, "stale task (sweep): no progress beyond 2x exec timeout")
                    .set(TaskRuntimeEntity::getEndedAt, LocalDateTime.now()));
            if (n > 0) {
                log.warn("[TaskRuntime] 周期巡检：{} 个超时任务标记 failed（running/queued > 2x execTimeoutMs）", n);
            }
            return n;
        } catch (Exception e) {
            log.warn("[TaskRuntime] 周期巡检失败（不影响主流程）：err={}", e.getMessage());
            return 0;
        }
    }

    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= DIGEST_MAX_CHARS ? s : s.substring(0, DIGEST_MAX_CHARS);
    }
}
