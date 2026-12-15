package com.gewu.module.agent.service;

import com.gewu.module.agent.dto.AgentStreamResponse;
import com.gewu.module.agent.gateway.ToolApprovalGateway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.FluxSink;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * V2.17.3 第二批：审批网关状态机回归（mid-01 事件唤醒重构后的并发行为）。
 *
 * <p>路径覆盖：决策到达即时唤醒（approve/reject）/ SSE 取消检测 / 超时拒绝 /
 * 未知凭证不误伤 / rejectAndNotify 全链路（闸门+落库+唤醒）。
 * 超时与轮询经实例可变字段覆写（生产默认常量不变），支撑秒级测试。</p>
 */
@ExtendWith(MockitoExtension.class)
class AgentApprovalWaiterStateMachineTest {

    @Mock
    private AgentExecutionService executionService;

    @Mock
    private FluxSink<AgentStreamResponse> sink;

    private AgentApprovalWaiter waiter;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();

    @BeforeEach
    void setUp() {
        waiter = new AgentApprovalWaiter(executionService);
        lenient().when(sink.isCancelled()).thenReturn(false);
        // 缩短超时（600ms）与轮询（50ms）：实例字段覆写，生产常量不动
        waiter.approvalTimeoutMs = 600L;
        waiter.pollIntervalMs = 50L;
    }

    private Future<Boolean> waitAsync(String toolCallId) {
        return pool.submit(() -> waiter.waitDecision(sink, toolCallId));
    }

    @Test
    @DisplayName("决策到达（批准）：即时唤醒返回 true，凭证表清理")
    void decisionArrivesWaitsAndReturnsTrue() throws Exception {
        Future<Boolean> f = waitAsync("c1");
        Thread.sleep(150);
        assertTrue(waiter.completeDecision("c1", true), "挂起中的凭证应被唤醒");
        assertTrue(f.get(2, TimeUnit.SECONDS), "批准路径应返回 true");
        assertFalse(waiter.completeDecision("c1", true), "决策后凭证应已移除");
    }

    @Test
    @DisplayName("决策到达（拒绝）：返回 false")
    void decisionArrivesRejects() throws Exception {
        Future<Boolean> f = waitAsync("c2");
        Thread.sleep(150);
        assertTrue(waiter.completeDecision("c2", false));
        assertFalse(f.get(2, TimeUnit.SECONDS), "拒绝路径应返回 false");
    }

    @Test
    @DisplayName("SSE 取消：看护线程检测到 isCancelled 后返回 false")
    void sseCancelledReturnsFalse() throws Exception {
        Future<Boolean> f = waitAsync("c3");
        Thread.sleep(150);
        when(sink.isCancelled()).thenReturn(true);
        assertFalse(f.get(2, TimeUnit.SECONDS), "取消后应返回 false");
    }

    @Test
    @DisplayName("超时：看护线程到 deadline 完成 future（false）")
    void timeoutRejects() throws Exception {
        long start = System.currentTimeMillis();
        Future<Boolean> f = waitAsync("c4");
        Boolean r = f.get(3, TimeUnit.SECONDS);
        long elapsed = System.currentTimeMillis() - start;
        assertFalse(r, "超时应返回 false（拒绝）");
        assertTrue(elapsed < 2500, "覆写后的超时应在 ~600ms 返回，实际 " + elapsed + "ms");
    }

    @Test
    @DisplayName("未知凭证 completeDecision：返回 false（不误伤其他挂起项）")
    void unknownToolCallIdNoop() {
        assertFalse(waiter.completeDecision("no-such-id", true));
    }

    @Test
    @DisplayName("rejectAndNotify：闸门拒绝 + 落库 + 唤醒挂起线程")
    void rejectAndNotifyFlow() throws Exception {
        ToolApprovalGateway gateway = waiter.getGatewayForTest();
        gateway.check("c5", "search", "测试工具", java.util.Map.of("query", "x"), null, null, false, null);

        Future<Boolean> f = waitAsync("c5");
        Thread.sleep(150);
        String msg = waiter.rejectAndNotify("c5", "用户拒绝");
        assertTrue(msg.contains("审批拒绝"));
        verify(executionService, times(1)).finalizeApproval("c5", "rejected");
        assertFalse(f.get(2, TimeUnit.SECONDS));
    }
}
