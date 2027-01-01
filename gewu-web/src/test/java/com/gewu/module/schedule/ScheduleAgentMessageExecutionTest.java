package com.gewu.module.schedule;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.gewu.module.agent.dispatch.AsyncTaskDispatcher;
import com.gewu.module.agent.dispatch.DispatchContext;
import com.gewu.module.agent.dispatch.TaskRuntimeService;
import com.gewu.module.schedule.entity.ScheduleEntity;
import com.gewu.module.schedule.service.ScheduleExecutionService;
import com.gewu.module.user.entity.User;
import com.gewu.module.user.service.UserService;
import com.gewu.module.workflow.engine.WorkflowGraph;
import com.gewu.module.workflow.entity.WorkflowRuntimeEntity;
import com.gewu.module.workflow.mapper.WorkflowRuntimeMapper;
import com.gewu.module.workflow.mapper.WorkflowRuntimeNodeMapper;
import com.gewu.module.workflow.node.EndNodeHandler;
import com.gewu.module.workflow.node.KnowledgeRetrievalNodeHandler;
import com.gewu.module.workflow.node.LlmNodeHandler;
import com.gewu.module.workflow.node.StartNodeHandler;
import com.gewu.module.workflow.service.WorkflowDefinitionRegistry;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.12.0 R5/T5.1：agent_message 真实触发派发测试（纯逻辑，Mockito 全 mock）。
 *
 * <p>覆盖：payloadRef JSON 解析与派发受理（task_type=agent_message / task_runtime 留档同款 /
 * runId 串联）、消耗归属创建者（creator_id → userId 进入 DispatchContext）、
 * 无人值守标记、创建者缺失/payload 非法时失败留档不派发、workflow_run 分支不受影响。</p>
 */
class ScheduleAgentMessageExecutionTest {

    private TaskRuntimeService taskRuntimeService;
    private AsyncTaskDispatcher dispatcher;
    private UserService userService;
    private StartNodeHandler start;
    private LlmNodeHandler llm;
    private KnowledgeRetrievalNodeHandler retrieval;
    private EndNodeHandler end;
    private ScheduleExecutionService service;

    @BeforeAll
    static void initTableInfo() {
        // LambdaQueryWrapper 依赖 MP TableInfo 缓存，纯单测需手工初始化（对齐 ScheduleServiceTest）
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ScheduleEntity.class);
    }

    @BeforeEach
    void setUp() {
        taskRuntimeService = mock(TaskRuntimeService.class);
        dispatcher = mock(AsyncTaskDispatcher.class);
        userService = mock(UserService.class);
        // 节点处理器 type() 须返回不同非空值（WorkflowEngine 按 type 建 map，null 会撞 Duplicate key）
        start = mock(StartNodeHandler.class);
        llm = mock(LlmNodeHandler.class);
        retrieval = mock(KnowledgeRetrievalNodeHandler.class);
        end = mock(EndNodeHandler.class);
        when(start.type()).thenReturn("start");
        when(llm.type()).thenReturn("llm");
        when(retrieval.type()).thenReturn("knowledge_retrieval");
        when(end.type()).thenReturn("end");
        service = new ScheduleExecutionService(
                taskRuntimeService, mock(WorkflowDefinitionRegistry.class),
                start, llm, retrieval, end,
                mock(WorkflowRuntimeMapper.class), mock(WorkflowRuntimeNodeMapper.class),
                dispatcher, userService,
                mock(com.gewu.module.billing.service.TenantBillingService.class),
                mock(com.gewu.module.agent.registry.AgentRegistry.class),
                mock(com.gewu.module.agent.service.BotExecutionService.class));
        // 受理留档默认成功（recordFailedDirectly 依赖返回值推进状态机；workerAgentId 为 null，用 any() 匹配）
        when(taskRuntimeService.recordQueued(any(), any(), any(), any(), any()))
                .thenReturn(true);
    }

    private static ScheduleEntity schedule(Long id, String creatorId, String payloadRef) {
        ScheduleEntity row = new ScheduleEntity();
        row.setId(id);
        row.setName("agent-message-" + id);
        row.setIntervalSeconds(60L);
        row.setPayloadType(ScheduleExecutionService.TYPE_AGENT_MESSAGE);
        row.setPayloadRef(payloadRef);
        row.setEnabled(1);
        row.setCreatorId(creatorId);
        return row;
    }

    private static User user(Long id, String username) {
        User u = new User();
        u.setId(id);
        u.setUsername(username);
        return u;
    }

    @Test
    void agent_message真实触发_以创建者身份派发且留档同款() {
        ScheduleEntity row = schedule(5L, "alice",
                "{\"agent\":\"worker-a\",\"message\":\"生成交接日报\"}");
        when(userService.findByUsername("alice")).thenReturn(user(7L, "alice"));
        when(dispatcher.submit(anyString(), anyString(), anyString(), any(DispatchContext.class)))
                .thenReturn("run-9");

        String runId = service.execute(row);

        assertThat(runId).isEqualTo("run-9");
        // task_type=agent_message 留档同款；message 取自 payloadRef JSON；runId 由派发链路串联
        verify(dispatcher).submit(eq("agent_message"), eq("worker-a"),
                eq("生成交接日报"), any(DispatchContext.class));
        // 受理登记由派发链路完成，本服务不重复写 task_runtime
        verify(taskRuntimeService, never()).recordQueued(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void 消耗归属创建者_dispatch上下文携带creator与无人值守标记() {
        ScheduleEntity row = schedule(6L, "bob",
                "{\"agent\":\"worker-b\",\"message\":\"巡检报告\"}");
        when(userService.findByUsername("bob")).thenReturn(user(42L, "bob"));
        when(dispatcher.submit(anyString(), anyString(), anyString(), any(DispatchContext.class)))
                .thenReturn("run-x");

        service.execute(row);

        ArgumentCaptor<DispatchContext> captor = ArgumentCaptor.forClass(DispatchContext.class);
        verify(dispatcher).submit(eq("agent_message"), eq("worker-b"), eq("巡检报告"), captor.capture());
        DispatchContext ctx = captor.getValue();
        // token 消耗归属：子会话/llm_call_log 按 parentUserId=创建者 userId 落库
        assertThat(ctx.getParentUserId()).isEqualTo(42L);
        // 受理来源/会话挂父：schedule:{id}（触发历史查询键）
        assertThat(ctx.getParentSessionId()).isEqualTo("schedule:6");
        // T5.2：无人值守标记——审批类工具自动跳过并留档
        assertThat(ctx.isUnattended()).isTrue();
    }

    @Test
    void agent_message创建者缺失_失败留档不派发() {
        ScheduleEntity row = schedule(7L, "ghost", "{\"agent\":\"w\",\"message\":\"m\"}");
        when(userService.findByUsername("ghost")).thenReturn(null);

        String runId = service.execute(row);

        assertThat(runId).isNotBlank();
        // 受理前失败仍留档（task_type=agent_message，载荷摘要是原始 payloadRef），且绝不派发
        verify(taskRuntimeService).recordQueued(eq(runId), eq("agent_message"),
                eq(null), eq("schedule:7"), eq(row.getPayloadRef()));
        verify(taskRuntimeService).markRunning(runId);
        ArgumentCaptor<String> msg = ArgumentCaptor.forClass(String.class);
        verify(taskRuntimeService).markFailed(eq(runId), msg.capture(), any());
        assertThat(msg.getValue()).contains("创建者不存在");
        verify(dispatcher, never()).submit(anyString(), anyString(), anyString(), any());
    }

    @Test
    void agent_message载荷非法_失败留档不派发() {
        ScheduleEntity row = schedule(8L, "alice", "不是JSON");
        String runId = service.execute(row);

        assertThat(runId).isNotBlank();
        verify(taskRuntimeService).recordQueued(eq(runId), eq("agent_message"),
                eq(null), eq("schedule:8"), contains("不是JSON"));
        ArgumentCaptor<String> msg = ArgumentCaptor.forClass(String.class);
        verify(taskRuntimeService).markFailed(eq(runId), msg.capture(), any());
        assertThat(msg.getValue()).contains("agent_message 受理失败");
        verify(dispatcher, never()).submit(anyString(), anyString(), anyString(), any());
    }

    @Test
    void workflow_run分支不受R5改动影响() {
        ScheduleEntity row = new ScheduleEntity();
        row.setId(9L);
        row.setName("wf-schedule");
        row.setIntervalSeconds(60L);
        row.setPayloadType(ScheduleExecutionService.TYPE_WORKFLOW_RUN);
        row.setPayloadRef("wf-1");
        row.setEnabled(1);
        row.setCreatorId("alice");

        // 定义不存在：仍走受理前 failed 留档（V2.11.0 既有语义）
        com.gewu.module.workflow.service.WorkflowDefinitionRegistry registry =
                mock(com.gewu.module.workflow.service.WorkflowDefinitionRegistry.class);
        when(registry.get("wf-1")).thenReturn(null);
        ScheduleExecutionService wfService = new ScheduleExecutionService(
                taskRuntimeService, registry,
                start, llm, retrieval, end,
                mock(WorkflowRuntimeMapper.class), mock(WorkflowRuntimeNodeMapper.class),
                dispatcher, userService,
                mock(com.gewu.module.billing.service.TenantBillingService.class),
                mock(com.gewu.module.agent.registry.AgentRegistry.class),
                mock(com.gewu.module.agent.service.BotExecutionService.class));

        String runId = wfService.execute(row);

        assertThat(runId).isNotBlank();
        ArgumentCaptor<String> msg = ArgumentCaptor.forClass(String.class);
        verify(taskRuntimeService).markFailed(eq(runId), msg.capture(), any());
        assertThat(msg.getValue()).contains("工作流定义不存在");
        verify(dispatcher, never()).submit(anyString(), anyString(), anyString(), any());
    }

    @Test
    void workflow_run调度触发_taskRuntime与workflowRuntime同runId() {
        WorkflowGraph graph = WorkflowGraph.fromJson("""
                {"id":"wf-sched","name":"调度工作流","nodes":[
                  {"id":"s","type":"start"},
                  {"id":"a","type":"llm"},
                  {"id":"e","type":"end"}],
                 "edges":[{"source":"s","target":"a"},{"source":"a","target":"e"}]}
                """);
        com.gewu.module.workflow.service.WorkflowDefinitionRegistry registry =
                mock(com.gewu.module.workflow.service.WorkflowDefinitionRegistry.class);
        when(registry.get("wf-sched")).thenReturn(graph);
        WorkflowRuntimeMapper runtimeMapper = mock(WorkflowRuntimeMapper.class);
        when(runtimeMapper.insert(any(WorkflowRuntimeEntity.class))).thenAnswer(inv -> {
            inv.getArgument(0, WorkflowRuntimeEntity.class).setId(101L);
            return 1;
        });
        ScheduleExecutionService wfService = new ScheduleExecutionService(
                taskRuntimeService, registry, start, llm, retrieval, end,
                runtimeMapper, mock(WorkflowRuntimeNodeMapper.class), dispatcher, userService,
                mock(com.gewu.module.billing.service.TenantBillingService.class),
                mock(com.gewu.module.agent.registry.AgentRegistry.class),
                mock(com.gewu.module.agent.service.BotExecutionService.class));

        ScheduleEntity row = schedule(9L, "alice", "wf-sched");
        row.setPayloadType(ScheduleExecutionService.TYPE_WORKFLOW_RUN);

        String runId = wfService.execute(row);

        assertThat(runId).isNotBlank();
        verify(taskRuntimeService).recordQueued(eq(runId), eq(TaskRuntimeService.TYPE_WORKFLOW),
                eq(null), eq("schedule:9"), eq("workflow:wf-sched"));
        ArgumentCaptor<WorkflowRuntimeEntity> rtCap = ArgumentCaptor.forClass(WorkflowRuntimeEntity.class);
        verify(runtimeMapper).insert(rtCap.capture());
        assertThat(rtCap.getValue().getRunId()).isEqualTo(runId);
        verify(taskRuntimeService).markCompleted(eq(runId), any(), any());
    }
}
