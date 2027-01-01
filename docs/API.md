# Gewu API 二开参考（T7）

> 面向二次开发者。基础地址 `http://<host>:8081`，所有接口（除 `/api/auth/login`、`/api/auth/register`）需 `Authorization: Bearer <token>`。统一返回结构 `R<T>`：

```json
{ "code": 200, "message": "success", "data": { }, "timestamp": "..." }
```

业务错误 `code != 200`；配额超限返回 `code = 429`；权限不足 `403`；未登录 `401`。

---

## 模块索引

| 模块 | Base 路径 | 说明 |
|---|---|---|
| 认证 | `/api/auth` | login/register/refresh/me/logout |
| 用户 | `/api/user` | profile/password |
| 对话 | `/api/chat` | 消息收发/会话管理/压缩与模型设置（27 端点，3 个控制器） |
| Agent | `/api/agent` | 对话（4 入口）/工具/审批/定义 CRUD |
| 知识库 | `/api/knowledge` | 文档上传/解析/检索 |
| 知识库实体 | `/api/knowledgeLibrary` | 库生命周期 CRUD（V2.14.0 R3：多库隔离） |
| 检索评测 | `/api/evals` | 检索质量评测 runner + 基线门禁（V2.12.0 R1，仅 ADMIN） |
| 长期记忆 | `/api/memory` | 记忆条目 CRUD（V2.11.0 R4，API 先行） |
| 监控 | `/api/monitor` | 统计/日志/模型排行/用量报表（T6） |
| 模型配置 | `/api/settings` | Provider CRUD/激活/连通性测试（T3，仅 ADMIN） |
| 提示词 | `/api/prompt` | 模板 list/create/execute/rollback |
| MCP 服务器 | `/api/settings/mcp-servers` | MCP 连接配置 + 启停/测试（V1.1.0 C3，仅 ADMIN） |
| 技能库 | `/api/settings/skills` | SKILL.md 扫描/目录配置/重扫（V2.0.0 + V2.0.1，仅 ADMIN） |
| 插件仓库 | `/api/settings/plugins` | 插件清单/一键安装/卸载（V2.0.0，仅 ADMIN） |
| 工具风险 | `/api/settings/tool-risks` | 风险分级快照/提级/沙箱探针（V2.1.0 + V2.4.0，仅 ADMIN） |
| 工作流 | `/api/workflow` | 工作流定义/运行（SSE）/运行历史（V2.9.0 R2） |
| 定时调度 | `/api/schedules` | 调度 CRUD/启停/触发历史（V2.11.0 R2，仅 ADMIN） |
| 审计日志 | `/api/settings/audit-logs` | 管理面操作留痕查询（V2.4.0，仅 ADMIN） |
| 可观测 | `/actuator` | health/metrics/prometheus（V2.2.0） |

### 权限模型（V2.22.0 R-B）

- 权限点为「动词:资源」扁平 key（如 `settings:manage`），注册于 `sys_permission` 表；角色-权限点分配见 `sys_role_permission`（ADMIN 角色授全部，行为零变化）
- 服务端：`@EnableMethodSecurity` + `@PreAuthorize("hasAuthority('key')")` 与 SecurityConfig URL 前缀规则双层兜底；启动自检 `PermissionRegistrySelfCheck` 保证注解 key 必已注册（fail-fast）
- 已登记者：`settings:manage` / `agent:definitions:manage` / `agent:approval:manage` / `knowledge:ops` / `evals:manage` / `trace:view` / `schedules:manage` / `workflow:definitions:manage`
- 客户端：`GET /api/auth/me` 与登录响应 `data.user.accessCodes` 返回权限点集合（ADMIN = 全部；前端统一权限判断用，不再各处手写 isAdmin）

---

## 对话（/api/chat）

> 实现侧拆为三个控制器（`ChatController` 消息链路 / `ChatSessionController` 会话生命周期 /
> `ChatSettingsController` 压缩与模式），共享 `/api/chat` 前缀，对外契约不变。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/session` | 创建会话 |
| POST | `/session/active` | 获取或创建（幂等复用） |
| GET | `/sessions` | 会话列表 |
| GET | `/session/{id}` | 会话详情 |
| GET | `/session/{id}/messages` | 历史消息（V2.13.2：assistant 消息携带 `evidence` 溯源证据 JSON 数组；V2.16.0：证据条目含 `verifiedConfidence` 引证置信信号，`content` 已剥离越界 `[n]` 引用） |
| GET | `/session/{id}/stats` | 会话 token 统计（P1/mid-06：归属校验，非 owner/admin 返回 403） |
| DELETE | `/session/{id}` | 删除会话（**级联删除其全部派生子会话与子消息**，V2.8.1；子会话无子级，单层遍历） |
| POST | `/session/{id}/clear` | 清空历史 |
| POST | `/message` | 同步对话（P0/sec-01：携带 `sessionId` 时强制归属校验，非 owner/admin 返回 403） |
| POST | `/upload` | 上传对话附件（multipart: file，≤10MB）。按扩展名分流：图片（jpg/jpeg/png/webp/gif）→ 返回预签名 URL；文档（pdf/docx/txt/md/csv）→ 返回 { key, url, name } |
| POST | `/message/stream` | 流式发送聊天消息（SSE）；V2.13.2 配套：请求体可携带 `clientMsgId`（前端自动生成 UUID）——服务端 2 分钟窗口内同 ID 重复请求拒收（幂等去重，防外部重放双写 user 消息），未携带则放行（向后兼容） | 流式对话（SSE） |
> **多模态与文档附件（V2.5.0 M1/M2）**：`/message` 与 `/message/stream` 接受三种附件字段——
> `imageKeys`（图片 object key，后端读字节转 base64 入模；云端无法访问自部署 MinIO，故不能传 URL）、
> `fileKeys`（文档 object key，后端抽取全文作为上下文注入，不进向量库、不产生知识库文档；V2.22.1 P1：注入预算 `chat.attachment.max-inject-chars` 可配，扫描件 PDF（文本 < `chat.attachment.min-pdf-text-chars`）自动渲染页图走 vision 链路，失败附件在上下文中显式标注）、
> `imageUrls`（仅前端展示用，不入模型）。
> 发送图片要求当前模型 `capability=multimodal`，否则返回 400 并附可读提示。
| POST | `/mode` | 切换会话模式 |
| GET | `/stream-status?sessionId=` | 流式生成状态（V2.13.1）：`{ inFlight, startedAt }`。流式内容完成才落库——刷新时若尾部 user 无 assistant 且在途，前端显示“正在生成”占位并轮询，避免误导性 typing 点；含 10 分钟僵尸条目兑底过滤 |
| GET | `/health` | 健康探活（激活模型 / provider / key 是否已配置） |
| GET | `/models` | 可用模型列表 |

### 会话管理扩展（V1.0.1 / V1.1.0）

| 方法 | 路径 | 说明 |
|---|---|---|
| PATCH | `/session/{sessionId}/title` | 重命名会话（body: remark）。**V2.16.0 标题自动升级**：新会话首条 exchange 时后端自动写占位名（首条用户消息前 12 字符）；首条回复成功完成后异步用 LLM 生成 ≤12 字标题并 CAS 升级（仅当 remark 仍等于占位名，用户已手动改名则永不覆盖）；失败/超时（10s）静默保留占位名。Agent 子代理内部工作会话不参与标题升级 |
| PATCH | `/session/{sessionId}/group` | 设置分组（body: groupName） |
| DELETE | `/groups/{groupName}` | 解散分组（会话回落「默认」） |
| GET | `/groups` | 分组列表 |
| POST | `/session/{sessionId}/derive` | **派生子会话**（克隆父 systemPrompt + 上下文摘要；仅一层防循环） |
| POST | `/session/{sessionId}/compact` | 压缩上下文（生成摘要并入 `context_summary`，旧消息标记 compressed） |
| GET | `/session/{sessionId}/context-usage` | 上下文用量（供前端判断是否需压缩） |
| GET | `/settings/compact` | 读取压缩配置（autoCompact / 阈值 / 保留条数） |
| POST | `/settings/compact` | 保存压缩配置（用户级） |
| GET | `/commands` | 斜杠命令清单 |
| POST | `/command/stream` | 执行斜杠命令（`/clear` `/reset` `/compact`，Flux 流式返回） |
| GET / POST | `/mode` | 读取 / 切换会话模式 |
| POST / GET | `/model` | 切换 / 读取当前模型 |
| GET | `/models` | 可用模型列表 |

> 对话接口受**限流**保护（V2.2.0），见「限流与配额」节。
**流式事件**（`text/event-stream`，`data:` 行 JSON）：`delta`（增量文本）/ `done` / `error`。Agent 事件见下节。

---

## Agent（/api/agent）

> 实现侧拆为三个控制器（`AgentChatController` 对话 / `AgentDefinitionController` 定义 CRUD /
> `AgentToolController` 工具与审批），共享 `/api/agent` 前缀，对外契约不变。

### 对话入口（5 个，均受 T6 配额闸门保护）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/chat` | 核心对话：agentId 指定走定义，否则全量工具 |
| POST | `/chat/simple` | 简单模式 |
| POST | `/chat/smart` | 智能路由模式 |
| POST | `/chat/stream` | 流式（SseEmitter，`text/event-stream`） |
| POST | `/chat/stream/session` | 会话模式流式（需 sessionId，多轮累计 token） |

请求体（`AgentChatRequest`）核心字段：`message`（必填）、`agentId`、`sessionId`、`modelId`、`systemPrompt`、`knowledgeDocumentIds`（请求级 RAG 文档）、`knowledgeBaseIds`（V2.11.0 R5 请求级库级 scope，单层知识库当前仅 `"default"`）、`ragTopK`、`userId`（废弃信任，服务端以登录态解析）。

### SSE 事件契约（十四类，跨版本向后兼容）

| eventType | 字段 | 说明 |
|---|---|---|
| `iteration` | iteration | 迭代轮次（1 起） |
| `thought` | content, iteration | 模型思考文本 |
| `delta` | content, iteration | 增量文本（逐 token，前端累计拼接） |
| `action` | toolName, toolInput, iteration | 调用工具 |
| `tool_result` | toolName, content, iteration | 工具观察结果 |
| `approval_required` | toolCallId, toolName, toolInput | 工具需审批（等待期服务端发 `ping` 心跳） |
| `rag` | ragHits, evidence?, run? | RAG 注入：>0 命中 / 0 无命中 / -1 检索失败；V2.9.1 起带 evidence/run，V2.11.0 R5 起 run 附带 `knowledgeScope{source,knowledgeBaseIds,documentIds}` 与 `skillIds` 绑定清单（前端 RunCard「本次绑定」展示行随本批次落地，无绑定数据不渲染）；V2.16.0 起证据条目携带 `verifiedConfidence`（`high`/`low`，引证防线②轻量校验信号，前端低置信证据打「待验证」徽标） |
| `done` | content, iteration, toolsUsed, modelId, inputTokens?, outputTokens? | 终态（会话模式带累计 token；V2.16.0 引证防线①：content 中越界 `[n]` 引用（n > 证据条数）已在服务端剥除，落库与推送同源） |
| `ping` | — | 心跳保活 |
| `error` | content | 出错（流不中断，前端提示） |
| `subagent_started` | runId, workerAgentId, childSessionId, content（task 摘要）, startedAt | **V2.10.0 R1** 子 Agent 派发受理（每子任务独立 runId） |
| `subagent_running` | runId, workerAgentId, childSessionId, startedAt | 子 Agent 执行开始（同 runId 串联） |
| `subagent_completed` | runId, workerAgentId, childSessionId, startedAt, durationMs | 子 Agent 执行成功（终态） |
| `subagent_failed` | runId, workerAgentId, childSessionId, content（失败原因）, startedAt, durationMs | 子 Agent 执行失败（终态，结果经 agent_dispatch 工具返回值照常回流） |

> 兼容规则：新增字段只在末尾追加；新事件类型前端按未知类型忽略处理。子 Agent 生命周期事件仅会话模式流式链路发出（按 parentSessionId 寻址），同步对话与子会话自身流不受影响。

### 内置派发工具（agent_dispatch / agent_dispatch_batch，V2.11.0 R1 双模）

同步为默认语义（与 V2.10.0 完全一致，零行为变化）；`async=true` 走 fire-and-forget：

- **受理**：授权校验（allowedWorkers/深度防护）同步完成后，任务入独立线程池执行并写入 `task_runtime`（状态 queued→running→completed/failed），立即返回 `runId`；四态生命周期事件（`subagent_started/running/completed/failed`）与 task_runtime 同 runId 串联，主会话 SSE 流照常推送。
- **认领**：父 Agent 下一轮工具循环可调用 `task_status(runId)`（查询状态/耗时/失败原因，可轮询）与 `task_result(runId)`（completed 返回结果摘要；failed 返回原因；未完成提示等待）。两个工具只读 task_runtime，SAFE 风险级，需在 Agent 定义 tool_ids 中勾选。
- **重启恢复**（T1.4）：应用启动时扫描 `task_runtime` 中 running 孤儿统一标记 `failed` + `errorMsg='server restart'`（简版恢复，不做断点续跑）。
- **执行超时预算**（V2.12.1 T3）：异步任务受理后注册看门狗，`GEWU_TASK_EXEC_TIMEOUT_MS`（默认 600000=10 分钟，`0`=关闭）内仍在 running 标记 `failed('exec timeout')` + 审计 `agent.exec_timeout`，执行线程尽力 interrupt 不强杀（详见定时调度节「运行时加固」）；调度触发受理另带确定性幂等键（V2.12.1 T1/T2，`task_runtime.idempotency_key`，重复投递不重复执行）。

> 同步/异步行为差异：同步派发的工具返回值就是子 Agent 执行结果（阻塞至完成）；异步派发返回受理回执（runId + 认领指引），结果需经 `task_result` 认领或消费 SSE 生命周期事件获取，本会话工具循环不阻塞。

### 工具与审批

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/tools` | 全量工具规格（P1/mid-06：需登录，原公开接口泄露内部工具面） |
| GET | `/health` | 健康探活（工具数 / 工具名清单 / 引擎标识） |
| GET | `/available-tools` | 当前可用工具 |
| GET | `/approval/pending` | 待审批列表（P1/mid-06：仅 ADMIN） |
| POST | `/approval/approve` | 批准（body: toolCallId） |
| POST | `/approval/reject` | 拒绝 |

### 定义 CRUD（模板即 `id` 前缀 `template-` 且 `enabled=false` 的定义）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET/POST | `/definitions` | 列表 / 创建 |
| PUT | `/definitions` | 更新（id 在 body，非路径参数） |
| DELETE | `/definitions/{id}` | 删除 |
| GET | `/definitions/enabled-list` | 已启用列表 |
| PUT | `/definitions/{id}/enabled` | 启停（query 参数 enabled=true/false） |
| POST | `/definitions/reload` | 热重载 |

定义 `config` 核心字段：`modelId`（绑定的对话模型名，V2.14.0 起失效回退激活模型并告警，不再抛错）、`maxIterations`、`temperature`、`maxTokens`、`requireApproval`（null=继承工具级 / true / false）、`knowledgeDocumentIds`（T5 定义级知识库绑定，请求级缺省时回退）、`knowledgeBaseIds`（库级绑定，V2.14.0 起指向真实知识库实体 `knowledge_library`，可多选；`"default"` 即默认库业务键）、`ragTopK`（1-10，默认 4）、`ragSimilarityThreshold`（V2.14.0 Agent 级相似度阈值，0~1，null=走全局配置）、`citationGate`（V2.16.0 Agent 级引证质量门槛，0~1，null=全局默认 0.55——绝对阈值随 embedding 模型漂移，库级绑定后可按库校准）。

**V2.11.0 P2 新增配置（均为 null/空 = 旧行为，服务端强制，前端仅展示）**：

| 字段 | 语义 |
|---|---|
| `allowedTools` | null/空=不额外限制；非空=仅列表内工具对该 Agent 可见可执行（与 toolIds 取交集），执行前二次复核；派发子 Agent 同样受自身白名单约束 |
| `sandboxPathAllowlist` | glob 路径白名单（null/空=不限制）；工具参数中的路径必须全部命中（deny 优先） |
| `sandboxPathDenylist` | glob 路径黑名单（null/空=不限制）；命中任一规则即拒绝执行 |
| `approvalPolicy` | `all`=全部审批 / `dangerous`=仅高危(写操作/未分级)工具审批 / `none`=免审批；null=沿用 `requireApproval` 旧语义（DANGEROUS 无条件审批的管理员兜底不变）；未知值回落旧语义 |

**知识 scope 优先级链**：请求 `knowledgeDocumentIds`/`knowledgeBaseIds` > Agent 定义 `knowledgeDocumentIds`/`knowledgeBaseIds` > 默认（不注入；显式绑定 `default` 库才是全库检索）。库级 ID 在检索时查 `knowledge_document` 聚合全部未删除文档 ID，与文档级 ID 合并去重，新增文档自动纳入；定义绑定不覆盖用户显式意图。

**违规拒绝与审计**：白名单外工具返回 `[权限拒绝]`，路径违规返回 `[沙箱路径拒绝]`，均不调用工具执行器并写 `audit_log`（`agent.tool_denied` / `agent.sandbox_path_denied`，success=0）。

---

## 知识库（/api/knowledge）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/upload` | 上传文档（multipart：file + 可选 kbId；V2.14.0 起缺省落默认库，显式传库不存在则报错。P0/sec-08：显式传库时校验归属——仅库创建人或 ADMIN 可向库中写入） |
| GET | `/documents?kbId=` | 文档列表（V2.14.0 起可按库过滤，缺省=全库管理视图；`status`：0=解析中 1=失败 2=已索引） |
| GET | `/document/{id}` | 详情 |
| DELETE | `/document/{id}` | 删除（级联清向量。P0/sec-08：仅文档创建人或 ADMIN） |
| GET | `/search?query=&topK=&kbId=` | 混合检索（V2.14.0 R1：kbId 可选，缺省=默认库；不再支持全库检索语义；相似度阈值默认 0.3。V2.15.0 起向量路按库的向量模型分组，命中结果附 `modelId`/`dimension` 可观测字段） |
| POST | `/reindex-tokens` | **V2.10.0 R2** 历史 chunk `content_tokens` 后台重索引（仅 ROLE_ADMIN）：jieba 补分词回填，异步每 200 条一批；返回 `{pending, alreadyRunning}`，不重复索引已有 tokens 的行 |
| POST | `/libraries/{kbId}/reembed` | **V2.15.0 R4/T2.4** 库切换向量模型 → 触发整库重嵌入（仅 ROLE_ADMIN）：前置维度失配拦截（T4.3），非原子切换、进度可查（重嵌入期间旧模型向量照常可检索，model_id 行级共存）；返回 `{alreadyRunning, targetModelId, progress}` |
| GET | `/libraries/{kbId}/reembed/progress` | **V2.15.0 R4** 重嵌入进度查询（仅 ROLE_ADMIN）：库内各模型向量行数 |

## 知识库实体（/api/knowledgeLibrary，V2.14.0 R3）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `` | 建库（`name` 必填唯一，`description` 可选；`embeddingProviderId` 可选 = 库级向量模型 id，null=全局默认（V2.15.0 R2）；id 生成 UUID 业务键） |
| GET | `/list` | 库列表（默认库置顶，created_time 升序） |
| GET | `/embedding-providers` | **V2.15.0 R2** 可选向量模型候选（llm_provider embedding 行，建库/编辑表单下拉源；仅 id/name/modelName/dimension/isActive 字段，不含任何密钥信息） |
| GET | `/{id}` | 详情（含 `documentCount` 已索引文档数） |
| PUT | `/{id}` | 更新（改 `name`/`description`/`embeddingProviderId`；name 唯一性校验；`embeddingProviderId` 传 null = 保持原值，非空校验供应商存在且 type=embedding）。P0/sec-08：仅库创建人或 ADMIN |
| POST | `/{id}/clear-embedding` | **V2.15.0 R2** 清空库级向量模型绑定（回退全局默认；显式 set null，PUT 传 null 是保持原值语义）。P0/sec-08：仅库创建人或 ADMIN |
| DELETE | `/{id}` | **级联软删**：库 + 库内全部文档标记 deleted=1（chunk 与 MinIO 对象不动）；返回 `{removedDocuments}`。默认库（`is_default=1`）与评测库（`evals`）删除拒绝；P0/sec-08：仅库创建人或 ADMIN |

> 库实体为多库隔离的一等对象（V2.14.0 R1）：检索显式按库过滤，未传库列表=不注入。Agent `config.knowledgeBaseIds` 指向库业务键，可多选（`"default"` 即默认库，存量配置零迁移）。
>
> **V2.15.0 R2 库级向量模型**：库可绑定独立 embedding 供应商（`embedding_provider_id`，可空=全局默认）；向量统一存独立向量表 `document_chunk_vector`（多维度/多模型并存，model_id 行级标记；全局默认组检索同时接纳 `legacy-global` 迁移存量向量，防旧向量不可召回）。检索向量路按库的向量模型分组——同模型多库只 embed 一次（T3.2），绝对阈值按组独立施加不跨组直比（T3.3）；库级模型失效时该库向量路降级空集、BM25 照常（T4.1）。切换向量模型 → `POST /api/knowledge/libraries/{kbId}/reembed` 整库重嵌入（非原子、进度可查）。

> 解析为异步：上传后轮询 `/documents` 至 `status=2` 再可用于 RAG 绑定。embedding 模型切换后存量文档需重建索引（v1.0 文档化方案，见 `docs/V1.0-PLAN.md`）。

---

## 检索评测（/api/evals，V2.12.0 R1）

> 仅 ROLE_ADMIN（SecurityConfig 强制）。评测集/语料/基线随仓维护在 `database/evals/`，
> 发布门禁步骤见 `docs/DEPLOY.md` §检索评测与发布门禁。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/run?updateBaseline=false` | 执行检索评测（进程内调 Service 层）：逐条调 `hybridSearch` 计算 recall@4 与 MRR；报告标注本次实际生效检索路径（`pathMode`：`vector`/`bm25-only`/`unavailable`），并与 `baseline.json` 同层基线比对；`message` 含门禁结论 |
| POST | `/run?updateBaseline=true` | 显式把本次结果写入同层基线快照（防顺手刷基线，跳过门禁比对；两路均不可用时拒绝写基线） |
| POST | `/run-answer?updateBaseline=false` | **V2.12.0 R4 T4.2 回答质量评测**：逐条走真实回答链路（检索注入 + `AgentService.chatSimple`），规则要点匹配计分（要点级 recall），门禁指标 `meanPointRecall` 与 `answer-golden-baseline.json` 的 `answer` 层基线比对（阈值规则同检索门禁）。本端点才走真实 LLM（消耗不归属对话用户）；无基线时 NO_BASELINE 不判失败 |

返回体核心字段（`data`）：

```json
{
  "pathMode": "vector",
  "vectorPathDetail": "vector=available；bm25 路 可用；路径分层比对说明：……",
  "timestamp": "2026-12-01T11:48:22+08:00",
  "caseFile": "retrieval-cases.json",
  "total": 72,
  "recallAt4": 1.0,
  "mrr": 1.0,
  "categoryStats": { "code": [1.0, 1.0, 12], "model": [1.0, 1.0, 24], "proper-noun": [1.0, 1.0, 24], "semantic": [1.0, 1.0, 12] },
  "baselineComparison": { "baselineRecallAt4": 1.0, "recallDrop": 0.0, "threshold": 0.05, "passed": true, "regressedCaseIds": null },
  "results": [ { "id": "proper-noun-01", "query": "…", "topK": 4, "hitCount": 1, "recall": 1.0, "firstHitRank": 1, "topResultDocName": "格物平台架构说明.md" } ]
}
```

- 断言锚定规则：期望命中以「文档名 + chunk 内容摘要 SHA-256 前 16 位」表达，**禁止 chunkId**（迁移重放不稳定）。
- 门禁阈值：recall@4 相对同层基线绝对下降 > 5% → `passed=false`（调用方据此判退出码）。
- 路径分层比对：向量路可用性翻转时只与 `bm25-only` 层基线比对，防误报；某层无基线时 `passed=true`（NO_BASELINE）。
- 双入口另一侧：test-profile runner `GEWU_EVALS_ENABLED=true mvn -o test -Dtest=RetrievalEvalGateTest`（无 HTTP 依赖）。

**回答质量黄金集（V2.12.0 R4）**：黄金集 `database/evals/cases/answer-golden.json`（首批 24 条，复用 P0 语料四类场景，标注格式 query + expectPoints[{point, keywords[]}]）；评分规则：要点命中任一 keywords 变体（转小写+去空白归一化子串）即计分，单条得分 = 命中要点/要点总数，门禁指标 = 全集平均要点召回。LLM-as-judge 仅预留 `AnswerJudge` 接口不实现。无 LLM 环境经 `gewu.evals.answer-generator=stub` 切换检索回显 stub（纯单测直接向 `AnswerEvalService` 注入 stub 生成器）。

---

## 长期记忆（/api/memory，V2.11.0 R4）

> 全部端点需认证，userId 从 SecurityContext 解析（不信任请求体）。API 先行，管理 UI 随后续前端批次。

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/entries` | 手动新增。body：`{content, category, agentId?, sessionId?}`，`category=fact\|preference\|decision`（缺省 fact）；`source` 服务端固定 `manual`。返回条目（`embeddingStatus=pending`），向量后台异步重算 |
| GET | `/entries?category=&enabled=` | 本人记忆列表（可选过滤），按 createTime 倒序；不返回 embedding 大字段 |
| DELETE | `/entries/{id}` | 删除本人条目（非本人返回 404） |

- 检索为内部能力（非公开端点）：`MemoryService.search(userId, query, agentId?, topN)` = 关键词路（jieba 分词 `ILIKE` OR + 7 天半衰时间衰减）+ 向量路（pgvector 余弦，阈值默认 0.2），两路 RRF(k=60) 融合；嵌入服务 401 时向量路降级空集。
- 会话开始（AgentService P8a 会话记忆注入点附近，仅首条消息）注入 Top-5 记忆正文，预算 ≤800 字，仅存在 enabled 记忆时注入。
- `source=auto`（会话结束 LLM 摘要抽取）本批次仅预留枚举，未实现，不接收外部传入。

---

## 监控（/api/monitor）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/stats` | 今日统计（调用数/token/费用/均延/错误率）。P0/sec-07：仅 ADMIN |
| POST | `/logs` | 调用日志分页（body: page/size/modelName/status/startDate/endDate）。P0/sec-07：ADMIN 全量；普通用户服务端强制 `userId=自己`（防横向读取他人记录） |
| GET | `/models` | 模型使用排行（今日）。P0/sec-07：仅 ADMIN |
| GET | `/usage/report?view=&days=` | **T6 用量报表**：view=`day|user|agent`，days 默认 7 上限 90。P0/sec-07：`view=user|agent`（跨用户/跨 Agent 聚合）仅 ADMIN，`view=day` 非 ADMIN 强制本人口径（V2.22.0 TC1 数据面修复，原为全平台聚合仅 ADMIN） |
| GET | ``/usage/self?days=`` | **V2.22.0 TC1：本人口径用量**（个人中心）：按日用量 + 当日配额快照（enabled/dailyLimit/todayUsed/remaining）；服务端强制 ``userId=自己``（sec-07 同款），无跨用户聚合；days 上限 90 |

`usage/report` 返回 `UsageReportView[]`：`groupKey`（日期/userId/templateName）、`label`（用户名，可空）、`callCount`、`inputTokens`、`outputTokens`、`totalTokens`、`totalCost`。数据源 `llm_call_log` 单表聚合；`template_name` 语义：`agent:{agentId}` / `agent-smart` / 其他为普通 chat。

### 配额（T6，env 配置）

```yaml
gewu:
  quota:
    enabled: false                  # 默认关闭，零配置兼容
    daily-token-limit: 200000       # 每用户每日 token 上限
```

环境变量：`GEWU_QUOTA_ENABLED`、`GEWU_QUOTA_DAILY_TOKEN_LIMIT`。生效范围：上述 5 个对话入口；userId 由服务端从 SecurityContext 解析（请求体 userId 不受信任）；超限抛 `BizException(429)`，**不做预扣**。

---

## 模型配置（/api/settings，仅 ROLE_ADMIN，T3）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET/POST | `/providers` | 列表（key 只回 `sk-****` 掩码）/ 保存（加密落库，保存即生效） |
| POST | `/providers/{id}` | 更新 |
| DELETE | `/providers/{id}` | 删除（激活配置删除后回退 yml activeModel） |
| POST | `/providers/{id}/activate` | 激活（chat 即时生效；embedding 见重建方案） |
| POST | `/providers/{id}/test` | 连通性测试（chat 微补全 / embedding 测维度） |

**V3.0.1 B4.1：平台模型只读视图（租户管理员可达性）**——模型挂载层级诊断：模型条目挂在平台级
provider（llm_provider 行 model_name）下，`llm_model` 拆表行存量未建，租户管理员调
`GET /api/settings/llm-models` 恒返回 `[]`，pricing-alerts 补救指令无法闭环。新增端点：

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/settings/platform-models?name=` | 平台模型清单只读视图（TENANT_ADMIN `tenant:model:manage` 可读）：合并 llm_model 条目与平台 provider 兑底行（kind=model / provider-fallback）；一律脱敏，不含任何密钥字段；读操作落审计 `platform.model_view_read` |

**模型能力标记（V2.5.0 M1.3）**：Provider 配置含 `capability` 字段（`text` 默认 / `multimodal`）。
对话侧据此做图片能力门禁——纯文本模型收到图片时返回 400 并附可读提示（含模型名与处置建议），
而非把图片发到模型侧换来晦涩报错。**未显式配置时按 `text` 处理**（安全默认）。

**V2.24.0：能力声明库表化**——新增 `capabilities` jsonb 数组（text/image/audio/video/tool_call/reasoning），vision 校验读 DB 动态生效（不重启）；yml `capability` 降级为种子兜底。新增端点：

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/catalog/resolve?ref=` | 内置目录预填：按模型 ref 前缀/通配匹配 capabilities/contextWindow（40 条内置模式，新增模型零输入体验） |
| POST | `/providers/{id}/sync-catalog` | 供应商 `/v1/models` 目录同步：拉全量模型逐条预填返回（管理员确认后保存，不自动落库） |
| POST | `/providers/{id}`（新增字段） | 保存时校验 fallback 链成员（必须已存在 chat 行、排除自身、去重保序；清链写 `[]`） |

**V2.24.0 R4：fallback 链 + 429 闸门**——`llm_provider.fallback_names` jsonb（有序回退模型）。LLM 调用瞬时错误（429/5xx/连接类）沿链自动切换并经 SSE thought 公告 `[模型切换]`；429 进入进程内冷却（Retry-After 解析，60s 上限 fail-fast）；原模型恢复自动切回公告 `[模型恢复]`。FATAL 错误（鉴权/参数）不重试。

**V2.24.0 R5：会话 pin 严格性分级**——`chat_session.pinned_model`：

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/chat/session/{sessionId}/model-pin` | body `{modelId}`：设置 pin（严格：该模型失败不回退）；`"default"` = 清 pin 走 fallback 链。仅 owner/admin |

密钥安全：AES-256-GCM（`v1:iv:ct`），密钥 env `GEWU_ENCRYPT_KEY`（`openssl rand -base64 48` 生成；未配置回退开发密钥，**生产必须配置**）。首次启动自动把 yml 内置模型种子导入 `llm_provider` 表。

---

## 提示词（/api/prompt）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/list` | 模板列表 |
| POST | `/create` | 新建模板（版本化）。P0/sec-06：仅 ADMIN（模板为全局资源） |
| POST | `/execute?name=` | 按模板渲染执行。P0/sec-06：受配额闸门保护（超限 429） |
| POST | `/rollback?name=&version=` | 回滚版本。P0/sec-06：仅 ADMIN |
| GET | `/{name}` | 模板详情 |

---

## MCP 服务器（/api/settings/mcp-servers，仅 ROLE_ADMIN，V1.1.0 C3）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/mcp-servers` | 配置列表 |
| POST | `/mcp-servers` | 新增（启用即连接 + 桥接工具） |
| POST | `/mcp-servers/{id}` | 更新 |
| DELETE | `/mcp-servers/{id}` | 删除（断开 + 注销工具） |
| POST | `/mcp-servers/{id}/enable` | 启用（连接 + 桥接） |
| POST | `/mcp-servers/{id}/disable` | 停用（断开 + 注销） |
| POST | `/mcp-servers/{id}/test` | 连通性测试（探测即断，不改状态） |

字段：`name`（唯一）、`transport`（首版仅 `http_sse`）、`endpoint`（SSE URL）、`enabled`、`toolAllow`（工具白名单，JSON 数组或逗号分隔；空=全量桥接，V2.0.1）。详见 [MCP.md](./MCP.md)。

---

## 技能库（/api/settings/skills，仅 ROLE_ADMIN，V2.0.0 + V2.0.1 + V2.7.0）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/skills` | Skill 列表（扫描目录下各子目录的 SKILL.md，解析 frontmatter 与指令段） |
| GET | `/skills/dir` | 当前生效目录 + 是否可读。响应含 `hostDir`（`GEWU_SKILLS_DIR_HOST` 透传的宿主机配置目录，仅展示用；未配置为 null） |
| POST | `/skills/dir` | 运行时切换目录并立即重扫（body: `{"dir":"..."}`；仅内存态，重启回退配置值） |
| POST | `/skills/rescan` | 手动重扫（返回 `count` 与 `dir`） |

**目录自动重扫（V2.7.0）**：WatchService 递归监听生效目录，SKILL.md 增删改事件防抖 1.5s 后自动全量重扫；目录运行时切换自动重启监听。

Skill 以「提示词包」形态注入 system prompt（只读，不执行其中指令）。目录配置见 [DEPLOY.md](./DEPLOY.md) `GEWU_SKILLS_DIR`。

---

## 插件仓库（/api/settings/plugins，仅 ROLE_ADMIN，V2.0.0 + V2.8.0）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/plugins` | 插件清单（内置样例首访自动灌入）。响应逐行含 `health`（`status`: connected/unreachable/unknown、`message`、`lastProbeAt`——V2.8.0 R3 健康状态机，60s 周期探活，list 触发异步探活） |
| POST | `/plugins` | 新增自定义条目（`code`/`name`/`transport`/`endpoint`/`toolAllow`） |
| POST | `/plugins/{id}/install` | 一键安装（登记 + 尽力连接；响应含 `connected` 标记） |
| POST | `/plugins/{id}/uninstall` | 卸载（删除登记 + 断开桥接） |
| DELETE | `/plugins/{id}` | 删除条目（内置不可删；已安装需先卸载） |
| POST | `/plugins/{id}/reconnect` | 运行时重连（enable 桥接 + 工具刷新；失败不抛异常，返回 `ok=false` 与原因。V2.8.0 R3） |

内置样例：`filesystem` / `fetch` / `time` / `memory`（端点为占位，需按 [PLUGIN.md](./PLUGIN.md) 改为真实地址）。

---

## 工具风险分级（/api/settings/tool-risks，仅 ROLE_ADMIN，V2.1.0 + V2.4.0）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/tool-risks` | 风险级快照 + 执行策略 + 沙箱健康状态 |
| POST | `/tool-risks/{toolName}` | 设置某工具风险级（body: `{"risk":"SAFE\|DYNAMIC\|EXTERNAL\|DANGEROUS"}`） |
| POST | `/tool-risks/sandbox/probe` | 沙箱诊断（固定动作：`health` / `timeout` / `crash` / `tool`） |

风险级语义：`SAFE`（只读）· `DYNAMIC`（含动态求值）· `EXTERNAL`（外部来源）· `DANGEROUS`（高危，无条件需审批）。执行策略由 `gewu.sandbox.policy.*` 决定（`direct`/`sandbox`/`disabled`）；沙箱不可用时按 `on-unavailable` 处理（默认 `reject`，fail-closed）。

---

## 审计日志（/api/settings/audit-logs，仅 ROLE_ADMIN，V2.4.0）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/audit-logs` | 查询审计记录 |

查询参数：`actor`（操作者）、`action`（如 `agent.create`）、`targetType`、`from` / `to`（ISO 时间）、`limit`（默认 100，上限 200）。

覆盖动作：`agent.create|update|delete|enable|disable`、`provider.create|update|delete|activate`、`plugin.create|install|uninstall|delete`、`tool.risk.set`、`session.clear|delete`、`group.dissolve`。`detail` 中密钥类字段（键名含 key/secret/token/password 等）一律掩码 `***`。

---

## 工作流（/api/workflow，V2.9.0 R2；V2.22.0 R-A 定义迁库）

工作流定义以 DB 表 `workflow_definition` 为真相源（V2.22.0 R-A 迁库，迁移 V23；`graph_json` 列存完整 WorkflowGraph JSON，结构校验在服务层）。原 `database/workflows/{id}.json` 文件保留为只读种子（重建环境用），不再作为运行时真相源。首批节点类型 `start` / `llm` / `knowledgeRetrieval` / `end`，出边可选 `condition` 条件表达式 `{{key}} == 'value'`。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/workflow` | 定义列表（仅启用；registry 快照） |
| GET | `/api/workflow/{id}` | 定义详情（JSON 结构） |
| GET | `/api/workflow/definitions` | 定义行列表（管理面：含禁用行与 version/creator 元数据）。**仅 ADMIN**（V2.22.0 R-A TA3） |
| POST | `/api/workflow/definitions` | 新建/更新定义（body 为完整 WorkflowGraph JSON，id 以 JSON 内为准；更新 version+1；保存后 registry 缓存重建）。**仅 ADMIN** |
| DELETE | `/api/workflow/definitions/{id}` | 删除定义（有运行历史禁删 409，审计留档保护；无历史物理删除）。**仅 ADMIN** |
| PUT | `/api/workflow/definitions/{id}/enabled/{0\|1}` | 启用/禁用（禁用为删除的替代出口：保留定义与历史）。**仅 ADMIN** |
| POST | `/api/workflow/{id}/run` | 运行工作流，**SSE 返回**（body: `{"input":{"query":"..."}}`）。P0/sec-06：受配额闸门保护（含 LLM 节点，超限 429） |
| GET | `/api/workflow/runs` | 运行历史（可选 `workflowId` 过滤，`limit` 默认 50）。P0/mid-06：ADMIN 全量；普通用户仅可见自己触发的运行（`workflow_runtime.triggered_by`，NULL 历史行仅 ADMIN 可见） |
| GET | `/api/workflow/runs/{runtimeId}` | 运行详情（含逐节点轨迹，对应 `workflow_runtime_node` 双表留档） |

**SSE 事件契约**：复用 Agent 对话流的 `AgentStreamResponse` 结构（`eventType`/`content`/`iteration`/`toolName` 等）——节点开始 = `action`（`toolName`=节点 id，`toolInput`=节点配置）、节点输出 = `tool_result`、知识检索命中 = `rag`、终态 = `done`（content=最终输出）、异常 = `error`。前端按未知事件类型忽略，与 Agent SSE 同一解析器兼容。每次运行生成 UUID `runId`，写入 `workflow_runtime.run_id`（V11 迁移）并附到每个 SSE 事件的 `runId` 字段，可直接用于 `/api/trace/{runId}` 聚合。

---

## 定时调度（/api/schedules，仅 ROLE_ADMIN，V2.11.0 R2）

cron 表达式（Spring CronExpression，6 位秒开头）与固定间隔秒数二选一；载荷绑定工作流运行（`workflow_run`）或 Agent 消息（`agent_message`，**V2.12.0 R5 起真实执行**）。每次触发写 `task_runtime` 一行留档（`parent_session_id='schedule:{id}'` 关联）；服务重启时启动钩子重算全部启用行的 `next_run_at`（错过的时间窗不补跑）。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/schedules` | 调度列表 |
| POST | `/api/schedules` | 新增调度（body: `{"name":"...","cron":"0 0 3 * * *","intervalSeconds":null,"payloadType":"workflow_run","payloadRef":"<工作流 id>","enabled":true}`；cron/intervalSeconds 必须二选一；workflow_run 载荷校验工作流定义存在；agent_message 载荷校验 `{"agent":"<非 master Agent id>","message":"<消息文本>"}` JSON 结构，message 必填） |
| PUT | `/api/schedules/{id}` | 更新/启停（body 同上，字段可省略表示不变；禁用时 `next_run_at` 置空，重启用自动重算） |
| GET | `/api/schedules/{id}/runs` | 最近触发历史（task_runtime 留档，含 status/durationMs/errorMsg，`limit` 默认 20） |
| GET | `/api/schedules/{id}/reconcile` | **V2.23.0 SC1** 单调度对账：`healthy` / `consecutive_failures`（连续失败 ≥3 告警，不自动禁用）/ `missing_runs`（有 lastRunAt 但无执行留档——调度器漂移嫌疑）；只告警不自动重跑（错过时间窗不补跑，对齐调度器既有取舍） |
| POST | `/api/schedules/promote?sourceRun=<runId>` | **V2.23.0 SC2** 调度升格：从触发历史固化为定时调度（body 同新增）；`sourceRun` 可选审计追溯（audit 事件 `schedule.promote`）；不做自动升格（意外建档风险大于便利） |

**触发语义**：调度器主循环 tick 10s 扫描 `enabled=1 AND next_run_at <= now`，逐任务完全隔离（单任务异常/留档异常均不阻断主循环与其余任务）；触发执行与工作流运行均以 `task_runtime` 留档可查。`workflow_run` 触发的 `runId` 同时写入 `task_runtime.run_id` 与 `workflow_runtime.run_id`（V11），两表同键。

**运行时加固（V2.12.1）**：

- **触发幂等（T1/T2）**：每次触发以确定性幂等键 `schedule:{id}:{scheduledTick 毫秒}`（本轮 `next_run_at` 时间戳）受理留档（`task_runtime.idempotency_key`，迁移 V12 唯一部分索引）。同一触发点被重复投递（调度器重试/多实例双跳/`next_run_at` 回写失败后的下轮重扫）时，幂等键命中既有受理行，返回既有 `runId` 且**不重复执行**；幂等键为 NULL 的行（既有调用路径）行为零改变（NULL 不参与唯一约束）。
- **触发重试（T4）**：触发失败（留档终态 failed：受理前失败或同步工作流执行失败）按指数退避重试，`GEWU_SCHEDULE_RETRY_MAX` 次（默认 `0`=关闭，建议生产置 `1`），退避基线 `GEWU_SCHEDULE_RETRY_BACKOFF_MS`（默认 `30000`），第 N 次重试幂等键加 `:attempt-N` 后缀。未受理（未留档）不重试；`agent_message` 异步受理成功即视为触发成功，受理后的异步执行失败不做调度级重试。重试次数经调度器日志留档。
- **执行超时预算（T3）**：异步派发任务受理后注册看门狗，`GEWU_TASK_EXEC_TIMEOUT_MS`（默认 `600000`=10 分钟，`0`=关闭）内仍在 running 的任务标记 `failed('exec timeout')` 并记审计（`agent.exec_timeout`）；对执行线程**尽力 interrupt 不强杀**——不响应中断的任务线程可能继续占用至自然结束，但其结果写入会被状态机拒绝（终态不可迁移）。排队等待不计入执行时长，看门狗仅对已进入 running 的行生效。

**agent_message 真实执行（V2.12.0 R5 T5.1/T5.2）**：触发时以调度创建者身份（`creator_id` 用户名 → `userId`）经 `AsyncTaskDispatcher` 异步受理派发：`task_runtime` 受理行 task_type=`agent_message`（受理来源 `schedule:{id}`，runId 与生命周期事件/子会话同键串联）；message 取自 payloadRef JSON。token 消耗归属调度创建者（子会话/llm_call_log 按 creator userId 落库）。无人值守策略：派发上下文 `unattended=true`——执行中审批类工具（含 DANGEROUS 兼底）自动跳过并留档（audit `agent.unattended_tool_skipped`），绝不挂死；**手动 chat 链路审批语义零改变**。无既有会话时由派发链路创建临时子会话（mode=agent，`parent_session_id='schedule:{id}'` 留档标注）；受理前失败（载荷非法/创建者不存在）仍以 failed 留档保证触发历史完整。

---

## 整体回放（/api/trace，仅 ROLE_ADMIN，V2.12.0 R2）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/{runId}` | 按轮次 runId 聚合单次执行链路，返回 `TraceView` JSON |

- **runId 语义（T2.0）**：每条 assistant 回答生成唯一轮次 runId（UUID），贯穿该轮检索/工具调用/生成；子代理派发沿用自身派发 runId 作子 span，父子关系经 `DispatchContext.parentTurnRunId` 透传（无新表），并经会话父子链（`chat_session.parent_session_id`）可查。
- **返回结构（T2.2）**：`{runId, generatedAt, llmCalls[], tokenUsages[], workflowRuns[], summary{llmCallCount, tokenUsageCount, workflowRunCount, totalPromptTokens, totalCompletionTokens, totalTokens, totalCost, workflowTotalDurationMs, errorCount}, lifecycleNote}`。
- **lifecycleNote**：生命周期事件语义说明——本项目无事件持久化表，子代理生命周期事件（subagent_started/running/completed/failed）经 SSE 实时推送不留档，回放仅含 token_usage + llm_call_log + workflow_runtime 三类数据（复核修正）。
- **数据来源（T2.1）**：V10 迁移为 `token_usage`/`llm_call_log` 新增 `run_id` 列 + 索引（只加列不改既有列语义）；V11 回归修复为 `workflow_runtime` 新增 `run_id` 列 + 索引（SSE / 调度触发写入，3 参引擎调用兼容为 NULL），回放按同键纳入 `workflowRuns` 与耗时汇总；`TraceExporter`（T2.3）为 OTel GenAI 导出预留接口，当前空实现，不引 SDK。

---

## 可观测（/actuator，V2.2.0）

| 方法 | 路径 | 认证 | 说明 |
|---|---|---|---|
| GET | `/actuator/health` | 公开 | 健康检查（容器探针用；详情需 ADMIN） |
| GET | `/actuator/metrics` | ADMIN | Micrometer 指标 |
| GET | `/actuator/prometheus` | ADMIN | Prometheus 格式指标 |

**traceId 贯穿**：请求可带 `X-Trace-Id`（缺失则自动生成 16 位），响应头回写；同一请求的全部日志可用该值 grep 串联。沙箱子进程亦透传同一 traceId。

---

## 限流与配额（V2.2.0）

| 层 | 触发条件 | 响应 |
|---|---|---|
| 限流 | 对话类 POST 接口超出令牌桶速率（`/api/chat*`、`/api/agent/chat*`；GET 只读查询不限流） | `429` + `Retry-After: <秒>` + `{"code":429,"message":"请求过于频繁，请 N 秒后重试"}` |
| 配额 | 用户当日 token 用量超上限 | `429` + `{"code":429,"message":"今日 token 配额已用完（used/limit）"}` |

**分层语义**：限流管**速率**（先行拒绝，被限请求不消耗配额）；配额管**每日总量**。两者错误码同为 429，靠 message 区分。阈值见 [DEPLOY.md](./DEPLOY.md) `GEWU_RATELIMIT_*`。

**HTTP 状态码（P1/mid-05）**：全局异常处理器返回**真实 HTTP 状态码**（此前全部 200 + body code）——`BizException` 的 code 直传为 HTTP 状态（401/403/404/429 等合法值；2xx 与未知值回落 500）。body 仍为 `{code,message,data}` 结构，前端按 `body.code` 分支的逻辑不受影响；按 `response.status` 处理的调用方（拦截器/网关/监控）自此可用。

**客户端 IP 解析（P1/mid-05）**：限流/审计/登录三处统一走 `ClientIpResolver`——`gewu.security.trust-forwarded-for=false`（默认）取 `remoteAddr`（直连部署不可被 XFF 伪造绕过限流）；部署在会重写 XFF 的可信反代后置 true。

---
## 企业化多租户（/api/billing + /api/agent/grants，V3.0.0 enterprise 分支：R1/R4/R5/R9）

> 仅 `enterprise` 分支（V3.0.0）；develop 线不含租户语义。除余额/记录外均需 `settings:manage` 或对应闸门。

### 计量计费（R1）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/billing/balance` | 本租户余额概览 |
| POST | `/api/billing/recharge` | 充值（审计留档） |
| GET | `/api/billing/records` | 计费流水（分页） |

### 企业管理面（R4）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET/POST | `/api/billing/tenants` | 租户列表 / 建租户（名唯一 + 初始化余额行） |
| POST | `/api/billing/tenants/{id}/enable\|disable` | 租户启停（停用即拒绝受理） |
| POST | `/api/billing/tenants/{id}/recharge` | 给租户充值 |
| GET | `/api/billing/stats/by-model` | 按模型聚合 calls/tokens/cost |
| GET | `/api/billing/stats/by-day?days=N` | 近 N 天按日消费 |
| GET | `/api/billing/pricing-alerts` | chat 模型无定价漏计费风险清单 |
| GET | `/api/billing/stats/fallback-pricing?tenantId=&days=` | 兑底价计费次数角标（审计事件 `billing.fallback_pricing` 计数，V3.0.1 B4.4；平台管理员可跨租户传 tenantId，租户侧不带则按本租户） |
| GET | `/api/settings/audit-logs?tenantId=` | 审计列表按租户过滤（V112） |

### 租户级工具配额（R5/T5.4）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/billing/tool-quotas?tenantId=` | 配额行 + 内置默认对照（EXTERNAL 8/30/1000、DANGEROUS 4/10/200：并发/每分钟/日额） |
| PUT | `/api/billing/tool-quotas` | upsert 覆盖（riskLevel 仅 EXTERNAL/DANGEROUS；enabled=0 旁路不限；pool_code 预留） |

超限语义（T5.4.3）：工具执行漏斗返回模型可见拒绝串（含 Retry-After 秒数）+ 审计 `agent.tenant_quota_denied`；进程内实现（多实例退化为单实例语义，对齐 RateLimitFilter 声明）。

### 租户视角代访（V3.0.0 企业化 UI 重构）

平台管理员（AdminAccounts 名单）请求携带 `X-Tenant-Id: <租户ID>` 头时，`TenantContextFilter` 以该租户上下文执行本请求：所有白名单表（sys_user/agent_definition/knowledge_*/workflow_definition/memory_entry/schedule/llm_provider/chat_session/bot_*）查询自动追加 `tenant_id = ?` 过滤——即“进入租户”视角。名单外用户携带该头一律忽略（无越权面）。不带头时平台管理员保持跨租户旁路行为不变。


**租户视角只读**：代访请求仅允许 GET/HEAD/OPTIONS，写方法直接 403（`租户视角仅支持查询/导出，不可新增或编辑`）。

### 用户账号与租户主账号（V3.0.0 企业化模型修正）

| 能力 | 说明 |
|---|---|
| GET `/api/user/members` | 平台管理员不带 tenantId 且未代访 → 全量用户（跨租户，MemberView 含 tenantId）；带 tenantId 或代访中 → 该租户用户；租户管理员始终本租户 |
| POST `/api/billing/tenants` | 建租户自动创建默认「租户」(TENANT) 角色的主/管理账号（用户名默认=租户名，冲突追加 `_t{id}`；随机初始口令仅响应体内一次性透出 `primaryAccount`） |
| PUT `/api/roles/{id}` | 内置角色（tenant_id NULL）权限点/名称/描述可由平台管理员配置（名单外仍 403）；删除仍仅限自定义角色 |
| 角色绑定边界 | 租户管理员在租户内建/绑用户仅可绑「普通用户」(USER) 或本租户自建角色；平台管理员不受限 |
### Agent 授权治理（R9）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/agent/grants/state/{agentId}` | 我对某 Agent 的授权状态（GRANTED/PENDING/NONE；判定查库不信任缓存/JWT） |
| POST | `/api/agent/grants/request/{agentId}` | 申请受限 Agent 使用授权（幂等防重，理由落库） |
| GET | `/api/agent/grants/pending` | 待审批清单（settings:manage） |
| GET | `/api/agent/grants/agent/{agentId}` | 某 Agent 授权全表（settings:manage） |
| POST | `/api/agent/grants/{id}/approve\|reject\|revoke` | 审批/拒绝（reason 落库）/回收（立即生效）（settings:manage） |

执行闸门（T9.4）：`agent_definition.requires_authorization=1` 的 Agent 在 4 个对话入口 + 子代理派发入口（含 master 经 agent_dispatch 派生，R5 下沉）统一校验；未授权 403 并提示申请。

### 自主 Bot（/api/agent/bots，R10/TR2+TR3，settings:manage ∨ agent:definitions:manage）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET/POST | `/api/agent/bots/{botId}/triggers` | 触发器列表 / 新建（schedule/event/manual；schedule 型同步落调度行，event 型即时挂事件总线） |
| DELETE | `/api/agent/bots/triggers/{triggerId}` | 删除触发器（schedule 型同步清理调度行） |
| POST | `/api/agent/bots/triggers/{triggerId}/enable\|disable` | 启停触发器（同步调度行） |
| POST | `/api/agent/bots/{botId}/invoke` | 手动触发一轮（{task}；余额预检→收件箱注入→异步派发，返回 runId） |
| GET/POST | `/api/agent/bots/{agentId}/inbox` | 收件箱列表（unread/consumed 过滤） / 投递消息（Bot 立即唤起消费） |

Bot 定义本体沿用 Agent 定义端点（`config.role='bot'`）；Bot 主体为 sys_user.user_type='bot'（禁登录）；事件集：agent.turn_completed / subagent.done / inbox.message（进程内总线，多实例语义同 R6 声明）。

---
## 认证（/api/auth）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/login` | 登录（返回 JWT）。请求体可携带 `deviceId`（客户端生成的稳定标识，localStorage UUID）——同用户同设备再登录仅失效旧设备 token，不同设备并行在线；设备上限 5 台，超出淘汰最久未活跃 |
| POST | `/register` | 注册（同样支持 `deviceId`） |

> **多设备语义（V2.7.0 P19）**：token 按 `(user_id, device_id)` 归属；改密码/主动登出仍为全端下线。未携带 `deviceId` 时由 User-Agent 派生兜底。 |
| POST | `/refresh` | 刷新令牌。P0/sec-04 三重校验：JWT 签名 + `typ=refresh` claim + DB 行有效（`status=1` 且未过 `refresh_expires_at`）——access token 不可冒充 refresh 续期，已登出行的 refresh 不可再用 |
| GET | `/me` | 当前用户 |
| POST | `/logout` | 登出（服务端令牌失效，替代 Redis 的 DB 校验）。P0/sec-04：同时失效同行的 refresh token |

---

## 扩展阅读

- 自定义工具开发：`docs/EXTEND-TOOL.md`
- 架构总览：`docs/ARCHITECTURE.md`
- 部署：`docs/DEPLOY.md`
- 版本规划：`docs/plan/ROADMAP.md` + `docs/plan/Vx.y.z-PLAN.md`
- 架构决策记录：`docs/decisions/`（ADR）
- MCP 接入：`docs/MCP.md`
- 插件仓库：`docs/PLUGIN.md`
