package com.gewu.module.agent.tools;

import com.gewu.module.agent.dispatch.AsyncTaskDispatcher;
import com.gewu.module.agent.dispatch.DispatchContext;
import com.gewu.module.agent.dispatch.DispatchScope;
import com.gewu.module.agent.dispatch.SubAgentResult;
import com.gewu.module.agent.dispatch.SubAgentRunner;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * V2.0.0 R1/T1.2：主 Agent 派发工具（agent_dispatch）
 *
 * <p>仅 master 角色 Agent（config.role=master）可用：AgentService.executeWithDispatch
 * 只为 master 会话建立派发上下文，本工具无上下文即拒绝。子 Agent 以独立子会话执行
 * （自动落库+监控），结果经工具返回值同步回流主 Agent 对话。</p>
 *
 * <p>安全边界（四层）：① 编排树仅一层（子执行中拒绝再派发）；② 仅 master 会话携带
 * 派发上下文；③ worker 必须在主 Agent config.allowedWorkers 清单内；④ worker 非 master
 * 且启用（runSubAgent 内校验），子 Agent 强制免审批。</p>
 *
 * <p>依赖方向说明：本类通过 {@link SubAgentRunner} 接口与 {@link DispatchScope}
 * 访问编排能力，<b>不直接依赖 AgentService</b>。这样 tools 包不会反向依赖 service 包
 * （service 依赖 ToolRegistry 已是 tools → service 的反向，直连会形成包级循环）。</p>
 *
 * <p>V2.11.0 R1 T1.2：新增 {@code async} 可选参数（默认 false 保持同步语义兼容）——
 * async=true 时立即返回 runId（fire-and-forget），子任务提交独立线程池执行，
 * 执行留档 task_runtime 并继续发布 V2.10.0 四态生命周期事件；
 * 父 Agent 下一轮工具循环可用 task_status(runId)/task_result(runId) 查询与认领。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentDispatchTool {

    private final SubAgentRunner subAgentRunner;

    private final AsyncTaskDispatcher asyncTaskDispatcher;

    @Tool(name = "agent_dispatch",
            value = "把一个任务派发给指定的子 Agent 执行。workerAgentId 必须是可用的子 Agent 标识；task 是交给子 Agent 的完整任务描述（自包含，子 Agent 看不到你们的对话历史）。默认同步等待并返回子 Agent 的执行结果摘要；async=true 时立即返回 runId 转入后台执行（不阻塞当前会话），随后用 task_status(runId) 查询进度、task_result(runId) 认领结果。长任务建议 async=true。")
    public String dispatch(
            @P("要派发的子 Agent 标识（workerAgentId）")
            String workerAgentId,
            @P("交给子 Agent 的完整任务描述，自包含且目标明确")
            String task,
            @P(value = "是否异步派发：true=立即返回 runId 后台执行（结果用 task_status/task_result 认领）；缺省 false 同步等待结果返回", required = false)
            boolean async) {
        // 1. 深度防护：子 Agent 执行中不允许再派发（编排树仅一层）
        if (DispatchScope.isActive()) {
            log.warn("[agent_dispatch] 深度防护触发：子执行中再派发被拒");
            return "[agent_dispatch] 拒绝：子 Agent 执行期间不允许再派发（编排树仅一层）";
        }
        // 2. 授权校验：仅 master 的会话执行携带派发上下文
        DispatchContext ctx = DispatchScope.current();
        if (ctx == null) {
            return "[agent_dispatch] 拒绝：仅 master 角色 Agent 可派发（当前会话未授权）";
        }
        // 3. 目标校验：worker 必须在 allowedWorkers 清单内
        List<String> allowed = ctx.getAllowedWorkers();
        if (allowed == null || allowed.isEmpty()) {
            return "[agent_dispatch] 拒绝：当前主 Agent 未配置 allowedWorkers 派发目标";
        }
        if (!allowed.contains(workerAgentId)) {
            return "[agent_dispatch] 拒绝：子 Agent [" + workerAgentId + "] 不在 allowedWorkers 清单内（可用: " + allowed + "）";
        }
        // V2.11.0 R1 T1.2：异步派发——受理即返回 runId，执行/留档/生命周期事件全部移交 AsyncTaskDispatcher。
        // 注意：所有授权校验已在上方同步完成，非法派发不会入队。
        if (async) {
            String runId = asyncTaskDispatcher.submit(workerAgentId, task, ctx);
            return "[agent_dispatch] 已受理异步任务：runId=" + runId + "（worker=" + workerAgentId + "）\n"
                    + "任务已提交独立线程池后台执行，本会话不被阻塞；"
                    + "可用 task_status(runId) 查询进度、task_result(runId) 认领结果。";
        }
        try {
            SubAgentResult result = subAgentRunner.runSubAgent(workerAgentId, task, ctx);
            return "子 Agent [" + workerAgentId + "] 执行完成（迭代 " + result.iterationCount()
                    + " 次，工具 " + result.toolsUsed() + "）：\n" + result.finalAnswer();
        } catch (IllegalArgumentException | IllegalStateException e) {
            log.warn("[agent_dispatch] 派发被拒：worker={}, {}", workerAgentId, e.getMessage());
            return "[agent_dispatch] 派发失败：" + e.getMessage();
        } catch (Exception e) {
            log.warn("[agent_dispatch] 子 Agent 执行异常：worker={}, {}", workerAgentId, e.getMessage());
            return "[agent_dispatch] 子 Agent 执行异常：" + e.getMessage();
        }
    }
}
