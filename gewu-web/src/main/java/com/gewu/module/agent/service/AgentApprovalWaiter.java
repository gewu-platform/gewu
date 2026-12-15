package com.gewu.module.agent.service;

import com.gewu.module.agent.dto.AgentStreamResponse;
import com.gewu.module.agent.gateway.ToolApprovalGateway;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.FluxSink;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 审批协调器：从 AgentService 抽出的「挂起等待 / 决策唤醒 / 审批终结落库」职责。
 *
 * <p>为什么单独成类：AgentService 曾同时承担编排主循环、审批挂起、会话落库、工具派发、
 * 文本处理五类职责（920 行）。审批这块状态独立（一个 gateway + 一张凭证表），
 * 与主循环只通过 toolCallId 交互，是低耦合的可剥离单元。</p>
 *
 * <p>为什么放在 {@code module.agent.service} 而非独立的 {@code agent.approval} 包：
 * 本类需要 {@link AgentExecutionService} 做审批终结落库，而后者同在本包。
 * 若把本类移到子包，会形成 {@code approval → service} 与 {@code service → approval}
 * 的包级双向依赖，与本次重构「消除循环依赖」的目标相悖。
 * 待 {@code AgentExecutionService} 下沉到叶子包后，本类可一并迁移。</p>
 *
 * <p>线程模型（P1/mid-01 重构）：{@link #waitDecision} 在 SSE 流式线程上一次阻塞
 * `future.get(timeout)`（事件唤醒，不忙轮询）；决策到达（{@link #completeDecision}，Controller 线程）
 * 或看护线程检测到超时/SSE 取消时完成 future 即时唤醒。凭证表用 ConcurrentHashMap 保证可见性。</p>
 */
@Slf4j
public class AgentApprovalWaiter {

    /** 审批等待：3 分钟超时兜底 */
    private static final long APPROVAL_TIMEOUT_MS = 3 * 60 * 1000L;

    /** 审批等待期心跳间隔 15s（防代理断连） */
    private static final long APPROVAL_PING_INTERVAL_MS = 15 * 1000L;

    /**
     * 审批闸门。由 new 创建而非 Spring Bean —— V2.1.0 的既有设计，
     * 因此风险分级来源必须在 {@link com.gewu.module.agent.service.AgentService#init()}
     * 中通过 setRiskSource 显式注入（自动注入对本实例无效）。
     */
    private final ToolApprovalGateway gateway = new ToolApprovalGateway();

    /** 挂起中的审批决策凭证：toolCallId → future（true=批准，false=拒绝／超时） */
    private final Map<String, CompletableFuture<Boolean>> decisions = new ConcurrentHashMap<>();

    /** 审批终结落库（checkpoint 叶子服务） */
    private final AgentExecutionService executionService;

    /** V2.17.5/F-幂等：已终结审批凭证（幂等键）——approve/reject 重复调用不再重复落库/误报 */
    private final java.util.Set<String> processedApprovals = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** V2.17.3 测试支援：可变超时/轮询参数（生产取常量默认，测试覆写后秒级验证；包级可见） */
    long approvalTimeoutMs = APPROVAL_TIMEOUT_MS;
    long pollIntervalMs = 200L;

    public AgentApprovalWaiter(AgentExecutionService executionService) {
        this.executionService = executionService;
    }

    /** 暴露闸门供编排主循环做 check / approve / reject 与启动期风险源注入 */
    public ToolApprovalGateway gateway() {
        return gateway;
    }

    /**
     * 重启恢复：把 DB 中 waiting_approval 的记录灌回内存队列。
     *
     * @return 恢复条数
     */
    public int restorePending() {
        Map<String, ToolApprovalGateway.ApprovalRequest> restored = executionService.restoreWaitingApprovals();
        if (restored == null || restored.isEmpty()) {
            return 0;
        }
        // getPendingApprovals 返回内部 Map 引用，可直接回填
        gateway.getPendingApprovals().putAll(restored);
        return restored.size();
    }

    /**
     * 流式循环内挂起等待审批决策（同一 SSE 流续跑）。
     *
     * <p>P1/mid-01 重构：事件唤醒替代 200ms 忙轮询——`future.get(timeout)` 让出 CPU，
     * 决策到达时 `completeDecision` 即时唤醒；心跳与 SSE 取消检测改由独立看护线程承担
     * （等待线程一次阻塞 `get` 即可，不再自旋）。轮询参数保留常量但仅看护线程使用。</p>
     *
     * @param sink       SSE 出口，用于发送心跳 ping
     * @param toolCallId 审批凭证
     * @return true=批准（原地执行工具），false=拒绝／超时／流已取消／异常
     */
    public boolean waitDecision(FluxSink<AgentStreamResponse> sink, String toolCallId) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        decisions.put(toolCallId, future);
        // 心跳 + 取消检测看护线程：daemon，超时/取消/断连时完成 future 主线程即醒
        Thread keeper = new Thread(() -> {
            long deadline = System.currentTimeMillis() + approvalTimeoutMs;
            long nextPing = System.currentTimeMillis() + APPROVAL_PING_INTERVAL_MS;
            try {
                while (!future.isDone()) {
                    if (sink.isCancelled()) {
                        future.cancel(true);
                        return;
                    }
                    if (System.currentTimeMillis() >= deadline) {
                        log.warn("[ApprovalGateway] 审批等待超时：toolCallId={}", toolCallId);
                        future.complete(false);
                        return;
                    }
                    if (System.currentTimeMillis() >= nextPing) {
                        sink.next(AgentStreamResponse.ping());
                        nextPing = System.currentTimeMillis() + APPROVAL_PING_INTERVAL_MS;
                    }
                    Thread.sleep(pollIntervalMs);
                }
            } catch (InterruptedException ignored) {
                // 看护线程被中断（主流程已结束），静默退出
            }
        }, "approval-keeper-" + toolCallId);
        keeper.setDaemon(true);
        keeper.start();
        try {
            // P1/mid-01：事件唤醒——阻塞至决策完成/超时/取消，不再 200ms 自旋占用线程
            return future.get(approvalTimeoutMs + approvalTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            // future 由看护线程负责超时完成；此处兜底（看护线程异常消失时仍能退出）
            future.complete(false);
            log.warn("[ApprovalGateway] 审批等待兜底超时：toolCallId={}", toolCallId);
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return false;
        } catch (Exception e) {
            log.error("审批等待异常：toolCallId={}", toolCallId, e);
            future.complete(false);
            return false;
        } finally {
            decisions.remove(toolCallId);
            keeper.interrupt();
        }
    }

    /**
     * 审批决策入口（由 Controller approve/reject 调用）：完成决策凭证唤醒挂起线程。
     *
     * @return true=确有挂起任务被唤醒
     */
    public boolean completeDecision(String toolCallId, boolean approved) {
        CompletableFuture<Boolean> future = decisions.get(toolCallId);
        if (future == null) {
            return false;
        }
        return future.complete(approved);
    }

    /**
     * 审批通过：闸门置 APPROVED → 落库 → 唤醒挂起的流式循环原地执行（避免双重执行）。
     */
    public String approveAndExecute(String toolCallId) {
        // V2.17.5/F-幂等：重复调用（网络重试/双击）不重复落库不误报——首决策生效
        if (!processedApprovals.add(toolCallId)) {
            return "已处理（重复调用忽略）";
        }
        var result = gateway.approve(toolCallId);
        if (result.getStatus() != ToolApprovalGateway.ApprovalStatus.APPROVED) {
            processedApprovals.remove(toolCallId);
            return "[审批失败] " + result.getMessage();
        }
        // V1.1.0 C2/T2.2：审批终结落库
        executionService.finalizeApproval(toolCallId, "approved");
        boolean woke = completeDecision(toolCallId, true);
        return woke ? "已批准，Agent 继续执行" : "已批准（当前无挂起任务，重试时放行）";
    }

    /**
     * 审批拒绝：闸门置 REJECTED → 落库 → 唤醒挂起线程（返回 false 走未通过分支）。
     */
    public String rejectAndNotify(String toolCallId, String reason) {
        // V2.17.5/F-幂等：同上；且拒绝/批准互斥——首个决策生效，后到决策不改写
        if (!processedApprovals.add(toolCallId)) {
            return "已处理（重复调用忽略）";
        }
        var result = gateway.reject(toolCallId, reason);
        // V1.1.0 C2/T2.2：审批终结落库
        executionService.finalizeApproval(toolCallId, "rejected");
        completeDecision(toolCallId, false);
        return "[审批拒绝] " + result.getMessage();
    }

    /** 当前挂起中的审批项（管理端查看） */
    public Map<String, ToolApprovalGateway.ApprovalRequest> getPendingApprovals() {
        return gateway.getPendingApprovals();
    }

    /** V2.17.3 测试支援：暴露内部闸门（包级可见，仅供同包测试验证状态机） */
    ToolApprovalGateway getGatewayForTest() {
        return gateway;
    }
}
