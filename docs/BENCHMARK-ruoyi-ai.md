# ruoyi-ai 代码级借鉴清单（对标研究）

> 研究日期：2026-11-17
> 对标项目：[ageerle/ruoyi-ai](https://github.com/ageerle/ruoyi-ai)（5845★ / Java / MIT / Spring Boot 3 + JDK17 + LangChain4j + MyBatis-Plus，与格物同技术栈）
> 源码：本地浅克隆 `C:\Users\25333\.openclaw\tmp\oss-analysis\github-ruoyi-ai`（另有 ruoyi-web 前端）
> 许可：MIT——可借鉴代码（保留版权声明）

## 结论总览

| # | 借鉴点 | 价值 | 时机 |
|---|---|---|---|
| 1 | **langgraph4j 工作流引擎**（核心发现） | 高 | V2.9.0+ 评估 spike |
| 2 | Rerank Provider 适配器 | 高（直接服务混合召回规划） | 随多路召回落地 |
| 3 | 节点 SPI 模式（AbstractWfNode + Config POJO） | 中 | 随工作流落地 |
| 4 | 运行时状态持久化（WorkflowRuntime 双表） | 中 | 随工作流落地 |
| 5 | Coding harness 分层（journal/recovery） | 中（远期参考） | Agent 运行可靠性演进 |
| 6 | 多向量库抽象 | 低-中 | 向量库需求增长时 |

## 1. langgraph4j 工作流引擎（核心发现）

**事实**：ruoyi-aiflow 的可视化工作流**不是自研引擎**，基于 `org.bsc.langgraph4j`（LangGraph 的 Java 移植，与 LangChain4j 同生态）：

- `WorkflowEngine.java`（338 行）：持有 `CompiledGraph<WfNodeState>`，SSE 流式执行（`StreamingChatGenerator`），checkpoint（`MemorySaver`）
- `WorkflowGraphBuilder.java`（246 行）：从 nodes/edges 构建 `StateGraph`——`edgesBySource/edgesByTarget` 索引、条件边（`AsyncEdgeAction`）、**子图**（`rootToSubGraph`）、**并行分支**（`GraphCompileNode`）、状态序列化（`ObjectStreamStateSerializer`）
- 节点 SPI：`AbstractWfNode` 基类 + 每节点一个类（start/answer/switcher/httpRequest/image/mailSend/googleSearch/knowledgeRetrieval 等）

**借鉴方式**：格物编排缺口（无 DAG/条件分支/join/并行分支）可直接引入 langgraph4j 依赖补齐——不需要自研引擎。学习其图构建（builder 索引化 edges）与 checkpoint/resume 模式，MIT 许可允许直接参考实现。

**格物落点**：`AgentService.chatStream`（工具循环）之外新增 workflow 模块；Agent 定义可绑定工作流作为执行单元。

## 2. Rerank Provider 适配器（直接服务多路召回）

**事实**：`org/ruoyi/chat/` 下 rerank 为供应商 API 适配器模式——统一 `RerankRequest/RerankResult` + 每供应商 DTO（`AliBaiLianRerankRequest`、`ZhipuRerankRequest`），`service/rerank/impl` 多实现。

**格物落点**：多路召回规划（BM25 tsvector + pgvector 向量 → RRF 融合）的精排步骤直接复用该模式——rerank 走 API 供应商（阿里百炼/智谱已有 gewu 模型配置），不需要本地 cross-encoder。

## 3. 节点 Config POJO 模式（即取即用）

`KnowledgeRetrievalNodeConfig.java`（109 行）：`@JsonProperty` 兼容字段（`knowledgeBaseUuid` 主 + `knowledge_id` 兼容，getter 回退）+ `@Min/@Max` 校验 + 默认值。适合格物的工具参数/节点配置定义。

## 4. 运行时状态持久化

`WorkflowRuntime` / `WorkflowRuntimeNode` 实体 + mapper：每次执行逐节点留档（输入/输出/状态）——可观测与断点恢复。与格物会话留档哲学一致；工作流落地时同步建 runtime 表。

## 5. Coding harness 分层（远期参考）

`chat/service/coding/harness/` 分包：`plan` / `loop(tool)` / `approval` / `journal` / `recovery` / `runtime` / `artifact` / `context` / `skill`——一个完整编码 Agent 的关注点分离。**journal + recovery**（运行日志 + 崩溃恢复）是格物 Agent 运行可靠性的下一级（审批 checkpoint 已有）。

## 6. 多向量库抽象（按需）

README 声明 Milvus/Weaviate/Qdrant 可选，`service/vector/impl` 多实现。格物 pgvector 单组件部署更简单——抽象层在向量库需求增长时再引入。

## 不借鉴项

- **WarmFlow OA 审批流**（`ruoyi-workflow` 模块 78 文件，FlwTask/请假审批）——是 OA 流程引擎非 AI 工作流，与命名直觉相反
- **媒体生成**（shortdrama/video/audio/image）——产品功能非框架能力
- **Sa-Token / RuoYi 基建**——格物自有 Spring Security 体系，借模式不借代码

## 附：omniinfer（gitlink）结论

Omni-Infer 为昇腾硬件推理加速工具集（Python，vLLM 兼容，P/D 分离、MoE EP 部署）——**推理基础设施层**，与格物（应用编排层）不同层，无框架借鉴。关联点：格物未来需昇腾私有化推理时，可作为 OpenAI 兼容推理后端接入。
