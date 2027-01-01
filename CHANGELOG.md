# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).


## [V3.0.1] - 2027-01-02（enterprise 分支：对标审计优化升级，tag `v3.0.1-ee`）

> V3.0.1-PLAN 四批次（docs/plan/V3.0.1-PLAN.md），目标：能力 L4 换代后的企业型细节收尾，对标行业基准以优于标准为目标。

### Added（B4 能力缺口五件）
- **B4.1 平台模型只读视图**：`GET /api/settings/platform-models`（TENANT_ADMIN `tenant:model:manage` 可读），合并 llm_model 条目 + 平台 provider 兜底行；无密钥字段输出，读操作落审计 `platform.model_view_read`——修复租户管理员看不到平台模型、定价补录无法闭环
- **B4.2 R8 存量定义快照 backfill**：AgentSnapshotBackfillRunner（应用启动任务，幂等只补无快照行，operator=system-backfill）；存量 11 条补建实证，`GET /{id}/versions` 全部非空
- **B4.4 兜底价计费通知化**：chargeUsage 兜底路径落审计 `billing.fallback_pricing`（tenantId/modelRef/cost）+ 角标端点 `GET /api/billing/stats/fallback-pricing`（租户侧强制本租户覆写，堵跨租户读审计）
- **B4.5 Bot 触发端到端修复**（两处真实链路缺陷）：BotTriggerService.createScheduleRow 补 creator_id 身份源 + 调度行挂 Bot 租户（原平台管理员建的 schedule 到点必失败）；ScheduleExecutionService.executeAgentMessage 对 role=bot 目标改走 BotExecutionService.invoke 统一语义（主体身份/余额预检/inbox 消费/审计）；冒烟 20/20 PASS（schedule 真实到点 + event 事件双路径）
- **B4.3 配额上移评估报告**：docs/plan/quota-distributed-eval.md（Redis 令牌桶/三闸 Lua 方案盘点，触发条件挂 ROADMAP，本轮不动代码）

### Added（前端 B1 标准件三件套 / B2 暗色对齐 + ⌘K / B3 本地化，gewu-web）
- **B1.1 批量操作**：GTable rowSelection 正式 API + GTableBatchBar 新组件，接线成员/租户/Agent/知识库文档 4 页
- **B1.2 内联校验**：GFormModal fields rules 透传 + required 自动生成 inline rule，8 处调用点迁移，硬编码拼接清零
- **B1.3 骨架屏**：GTable loading prop（Skeleton 列对齐），10 处页面接线
- **B2.1 暗色 token 对齐**：darkAlgorithm 注入 colorBgContainer/colorBgElevated/colorBorder/colorPrimary——三类离群色扫描归零
- **B2.2 ⌘K 命令面板**：CommandPalette 新组件（导航+管理+租户控制台命令源按权限/模块过滤，新建会话/租户/Agent 快捷动作，双语）
- **B3 本地化**：datetime.js 时间双格式（24h 相对/超出 Intl 绝对，8 处散落实现单源化）；format.js 数字缩写（tokens 1.2k/1.2M、金额 zh 万/en k 随 locale）；4 处「停用」danger→neutral 状态色语义统一（ui-spec §10）；html lang 随 locale 同步 + 监控 date-picker 化 + 路由/守卫/用户菜单/治理表迁词典（zh/en parity=0）

### Fixed（冒烟三轮顺带修复，详见对应 commit）
- P0 跨租户 IDOR `976a13f`、计费归属错位 `e412466`、R8 快照/回滚+审计 NPE `03d8e8a`、@提及三缺陷 `f7547ef`、AUTH-05/07 `aa4d2fd`、KB-04 403 语义 `6686f8a`、登录锁死 `61f5cd8`、对比度+label `ca9adc6`、i18n 键 `bf08527`、改密弹窗+时长 `bbe4406`、GFormModal import `275efbc`
- 前端存量阻塞：SectionMembers openCreate 未定义（建成员弹窗不可用）、AdminBotView h/Input 未导入、emailPh @ 转义白屏
- Prompt DELETE 端点 `e056fef`（审计顺带修复）

## [V3.0.0] - 2026-12-31（enterprise 分支单线：企业化多租户，Flyway V101~V116；merge `bd58525`）

> 单线纪律：enterprise 分支承载全部企业化能力；develop 不做 tenantId 功能。里程碑收口时合入主线并出 Release。

### 租户视角代访（企业化 UI 重构 #2）
- TenantContextFilter：平台管理员携带 `X-Tenant-Id` 头时以该租户上下文执行（进入租户视角）；名单外用户忽略该头。配套前端：租户管理主页（/admin/enterprise）+ 租户控制台
- 代访只读：代访请求仅允许 GET/HEAD/OPTIONS，写方法 403（租户视角仅查询/导出）
- 建租户自动创建默认「租户」(TENANT) 角色的主/管理账号（随机初始口令一次性透出 primaryAccount）
- 用户账号：GET /api/user/members 平台管理员无参返回全量（MemberView 含 tenantId）；租户管理员绑定边界=「普通用户」+ 本租户自建角色
- 内置角色：平台管理员可配置权限点/名称/描述（名单外仍只读；删除仍仅限自定义角色）（/tenant-console/:id）。

### R1 计量计费（V101~V104）
- llm_model 拆表 + 兼容视图；model_pricing 定价表；tenant_balance/billing_record；TenantBillingService（预检/充值/后扣幂等）+ PricingResolver；三入口计费挂钩、调度消耗归创建者租户
### R2 组织租户（V105~V107）
- tenant 表 + sys_user.tenant_id；TENANT_ADMIN 角色；must_change_password；租户拦截层（TenantContext + TenantLineInnerInterceptor + TenantContextFilter 挂 Security 链）
### R3 资源隔离（V108~V110）
- 九表置 tenant_id + 拦截白名单；向量检索 SQL 加租户过滤；库级 ACL（visibility + knowledge_library_share）；R3.5+R8 定义版本化（V111 快照/回滚/审计）
### R4 企业管理面（V112）
- TenantAdminService（租户列表/建/启停/充值）、BillingStatsService（by-model/by-day/pricing-alerts）、审计按租户
### R9 Agent 授权治理（V113）
- agent_grant + requires_authorization；申请/审批/拒绝/回收（判定查库）；执行闸门 4 对话入口；TENANT_ADMIN 角色授权
### R10 多 Agent 协作编排与自主 Bot（V116，2026-12-30）
- **TR1 Agent 事件总线**：AgentEventBus 进程内发布/订阅（agent.turn_completed / subagent.done / inbox.message；发布失败隔离不阻断主链路）；SubAgentLifecyclePublisher 挂 publishAgentEvent；BotEventBridge 启动挂载 event 型触发器
- **TR2 自主 Bot**：bot_trigger 触发器（schedule 型复用 ScheduleExecutionService 触发面——R5 租户上下文/预检/R6 CAS 全生效；schedule 行创建/启停/删除联动）；Bot 主体并入用户体系（sys_user.user_type='bot'，username=bot:{id}，禁登录）；BotExecutionService 统一收口（余额预检→收件箱注入→AsyncTaskDispatcher 异步派发→审计 agent.bot_triggered）
- **TR3 消息互发**：agent_message_inbox 收件箱（unread/consumed）；send_agent_message 工具（SAFE 级，派发上下文来源标识）；@提及唤起（对话消息 @agentId 自动投递）；管理端点 /api/agent/bots/*
- 取舍红线：Bot 不自主注册（管理员/租户管理员创建，agent:definitions:manage 闸门）；不碰 git/执行域；走既有工具风险边界与 R5.4 配额
### R7 流式 PII 脱敏（2026-12-30）
- **T7.1/T7.2**：`PiiRedactionService.StreamFilter` 有状态滑动缓冲过滤器——发射点=len-margin 保守尾区 + 跨界匹配回退（贪婪匹配未来可延长场景），仅下发不可能再被跨边界命中的安全前缀；接入 AgentService chatStream delta 通道（`GEWU_PII_REDACT_ENABLED=true` 生效，默认关零影响），三条 done 路径前冲刷缓冲（流式显示与 done 终稿/留档一致）
- **T7.3**：PiiRedactionStreamFilterTest 6 用例（跨 chunk 命中/分段=整段一致性/关闭旁路/未定型尾区/markdown 边界/跨迭代缓冲）；全量 566 绿

### R6 可多实例（2026-12-30）
- T6.1 调度 CAS 抢占（多实例双跳消除）／T6.2 gewu.task.pool-size 可配／T6.3 DEPLOY.md 多实例部署要点；ScheduleServiceTest +2 用例

### 角色归属划分 RBAC（V115，2026-12-30）
- TENANT_ADMIN 从 0 权限点授 9 项本租户管理权限；新增 agent:grants:manage / tenant:billing:manage / tenant:audit:view / tenant:model:manage；URL/方法/数据三层防线；docs/RBAC-MATRIX.md

### R5 运行时多租户适配（V114，2026-12-30）
- **T5.1 调度租户化**：schedule 实体挂 tenantId（创建取上下文、兜底按创建者归属回查）；执行以调度行租户上下文运行（显式快照 + finally 清理防串号），余额预检对准该租户
- **T5.2 异步上下文跨线程传递**：AsyncTaskDispatcher/agent_dispatch_batch 并行池**显式快照传参**（禁 InheritableThreadLocal——线程池复用串号）
- **T5.3 受理预检一致**：异步派发受理点补租户余额预检（429 拒收，与同步入口同语义）
- **T5.4 租户级工具/沙箱配额**（V114 tenant_tool_quota）：按租户 × 风险级（EXTERNAL/DANGEROUS）限并发/每分钟频次/日额，进程内实现（多实例退化单实例语义，对齐 RateLimitFilter 声明）；pool_code 预留不实现远程沙箱；超限模型可见拒绝串 + Retry-After + 审计 gent.tenant_quota_denied；管理端点 /api/billing/tool-quotas
- **R9 闸门下沉**：受限 Agent 授权校验从 Controller 层下沉到子代理派发入口（master 经 agent_dispatch 派生同样受控，查库判定）


## [v2.24.0] - 2026-12-28（模型管理能力升级：Model Hub M1+M2 + R4 failover + R5 pin 严格性）

### Added（模型能力与目录，对标 OpenClaw Model Hub）
- **capabilities 库表化**（V27 迁移）：`llm_provider.capabilities` jsonb 数组（text/image/audio/video/tool_call/reasoning）；vision 校验改读 DB 动态生效（不重启）；yml `capability` 降级为兜底种子；`mode` 脏值清理（运行时不再读，分类职责在 provider_type）
- **内置模型目录**（`model-catalog.json`，40 条模式）：glm/gpt/claude/gemini/qwen/deepseek/doubao/bge 系列——新增模型按 ref 前缀/通配匹配自动预填能力（零输入体验），`GET /api/settings/catalog/resolve`
- **供应商目录同步**：`POST /api/settings/providers/{id}/sync-catalog` 调 OpenAI 兼容 `/v1/models` 拉全量模型逐条预填
- **模型能力编辑**：设置页 chat 模型 capabilities 多选框 + 卡片能力徽标（多模态绿色高亮）+ i18n

### Added（故障转移与模型选择）
- **fallback 链 + 429 闸门**（V28 迁移 `llm_provider.fallback_names`）：进程内 per-model 冷却（Retry-After 解析、指数退避、60s fail-fast 上限）；错误分类 TRANSIENT/FATAL；瞬时错误沿链自动切换并公告 `[模型切换]`；恢复后自动切回公告 `[模型恢复]`（每状态变化一次）——对齐 openclaw model-failover 第二级
- **会话 pin 严格性分级**（V28 `chat_session.pinned_model`）：`POST /api/chat/session/{id}/model-pin`（owner/admin）；用户手选=严格（失败报错不静默回退），default=跟随 fallback 链——对齐 openclaw 选择来源四态语义；前端切换已有会话的模型弹确认
- **fallback 链成员校验**：保存时拦截不存在/自身/非 chat 成员（错误带可用列表）、去重保序；清链写 `[]`（updateById 忽略 null 坑修复）

### Fixed
- unpin 无效：updateById 忽略 null 字段，改 LambdaUpdateWrapper 显式 set null（故障注入冒烟暴露）
- 用户消息附件可见性：doc_names jsonb 落库（V26）+ 用户气泡 chips 渲染（刷新后仍可见）；用户消息 imageUrls 落库回放
- `/chat/stream/session` 附件漏传（V2.22.1 只接了 /chat/stream 与 /chat/smart）——三入口附件语义对齐

### 附近端线（gewu-web）
- V2.22.2 线：生成态交互对标 openclaw steer（输入框保持可编辑/发送变停止/Enter 注入）、Up/Down 输入历史回溯（dbb8c60）
- V2.24.0 前端：capabilities 多选/徽标、目录预填防抖、fallback 链编辑、pin 接线（782f409）

### Added（MA 记忆管线，对标 OpenClaw memory-core，写路径与回复路径分离）
- **origin 来源闭集**（V25 迁移）：`memory_entry.origin` = manual/agent/untrusted/system 四类（分类保守：来源不明按 untrusted，绝不默认 agent）；存量 source→origin 回填
- **episodic 候选层**：新表 `memory_candidate`——会话收尾钩子（MA2，sync/stream 汇合点）与压缩前 flush（CP2）写入；session-kind 门控（MA3）：cron/子Agent 会话结构性不产候选
- **后台 consolidation**（MA4，gewu 版 dreaming）：30 分钟单线程扫描，规则门去重 → 模型合并（JSON 结构校验，失败退 append-only）→ 晋级主表；候选终态必为 promoted/rejected；每 sweep 20 条上限
- **supersession 替代**（MA5）：替代锚列，同锚旧条目禁用（protected=1 手写条目硬闸不替代，V22 契约延续）
- **注入标注三态**（MA7）：手动 / 自动沉淀·日期 / 外部·待验证（untrusted 显式可察觉）
- 候选只从用户消息提取，AI 回复结构性不进候选（MA6 防召回回路）

### Changed（CP 长线程压缩，对标 OpenClaw compaction）
- **预算分桶**（CP1）：transcript 40k 预算——用户消息 1/2 逐条保留（裁 2000）、AI 消息 2/5 均匀抽样（裁 6000）、工具轨迹 1/10；缺口标注「…[省略 N 条]」；预算充足时行为与旧版一致
- **压缩前 flush**（CP2）：待压缩用户消息中的偏好/约定事实先提交记忆候选再生成摘要——压缩永不吃掉未沉淀记忆
- **质量 safeguard**（CP3）：摘要生成失败重试一次 → 再失败保原状不压缩（修复手动压缩失败 500）；空摘要视为失败防压缩标记空推进

### Added（SC 调度语义，对标 OpenClaw automations）
- **对账**（SC1）：`GET /api/schedules/{id}/reconcile`——连续失败 ≥3 告警、触发缺失漂移发现；只告警不自动重跑
- **升格**（SC2）：`POST /api/schedules/promote`——从触发历史固化为定时调度（audit `schedule.promote`）；不做自动升格
- **静默投递**（SC3）：`QuietDeliveryPolicy` 全局 23:00-08:00 跨午夜窗口、URGENT 直投；per-user 留 V3.0.0

### Added（n8n 静默后台，SUL 合规窄定位）
- **N8nTriggerNode**：workflow 新增 `n8nTrigger` 节点（webhookUrl/payload 模板渲染/timeoutMs；Spring 自动注册）；`gewu.n8n.allowed-host` 后端红线执行点防误配公网
- **compose 服务**：gewu-n8n（无端口映射、遥测关闭、凭据加密 `GEWU_N8N_ENCRYPTION_KEY`）
- **审计**（N4）：每次触发留 `workflow.n8n.trigger`（host/耗时/结果摘要/错误）
- 许可边界：终端用户经 UI/API/MCP/AI Agent 配置 n8n 工作流被 SUL 明确禁止——仅管理员预建、gewu 后端静默调用

### Tests
- 全量回归 540 全绿（基线 512 + MA 16 + SC 8 + N 4）

## [v2.23.0] - 2026-12-25（编排运行时对标升级：MA 记忆管线 + CP 压缩 + SC 调度 + n8n 静默后台）
## [v2.22.2] - 2026-12-25

> 段号校正（2026-12-25 收口）：本段内容原记为 v2.22.1，实际发版 tag 为 **v2.22.2**（2026-12-25 打于 `7da1727`）；v2.22.1 空缺不补——前端 UI 升级线（antd v4 等）随本段一并涵盖。

### Changed（仅前端 gewu-web；UI 升级 P0/P1/P2-a + 两轮走查修复）
- **设计令牌扩充**：:root 新增字阶 --text-2xs~2xl、动效刻度 --dur-1/2/3 + --ease-standard/spring、--z-*、--space-10/12；265 处字号 px 同值 token 化（视觉零变化）
- **按钮归一**：新增 components/ui/GButton（5 变体×4 尺寸，统一四态+loading）；27+ 自定义按钮类迁移收敛（净 -185 行），图标小钮/页签/卡片钮待后续 GIconBtn/GTab
- **antd v3.2.20 → v4.2.6**：main.js 样式入口 antd.css → reset.css；ConfigProvider theme token 与 :root 同源（#3370FF 等）+ 暗色 darkAlgorithm 替代手写 .ant-* 覆盖
- **a11y**：头部命中区 ≥44px、密集行内 ≥24px、用户下拉 role/Esc 回焦、10 处图标按钮补 aria-label
- **硬编码色清零**：audit A1-A9 全部归入令牌（含“假 token” fallback 恒生效的三件套）
- **空态归一**：新增 components/ui/GEmpty，PromptView 率先接入
- **动效体系**：引入 motion-v 2.15.0，品牌向微动效三处落地（ChatView 欢迎区竹芽入场/GEmpty 图标/ApprovalCard 滑入）；prefers-reduced-motion 双保险
- **知识库 IA**：新增库一级卡片视图（340px 卡片、描述全展示、文档数拉取），点击进库内三 Tab，返回钮回列表
- **智能模式 kb 交互改库级**：前端从文档级 knowledgeDocumentIds 切换到后端 V2.14.0 已有的 knowledgeBaseIds（多库，默认全库；未选=不传=不检索）；文档清单仅保留溯源卡名解析
- **设置分区独立页**：9 分区 v-if 单页切换（providers 归入模型设置页）
- **会话名显示**：设置页压缩提示改显会话 remark/title（原硬切 sessionId 前 8 位）

### Fixed
- 建库弹窗崩溃链（三连）：Modal.confirm content 回调 React 写法误用（形参 h 遮蔽渲染函数）+ 缺 import h + i18n 缺键 knowledge.msgs.ok
- AgentView 弹窗蒙层误用品牌蓝 45% → var(--overlay) 中性遮罩
- .ctx-ring-btn 样式体在命中区改造中丢失 → 恢复（裸按钮 UA 样式白盒）
- i18n 双语种清除 50 处 emoji 装饰前缀（brand-spec 红线）；审计导航图标补齐；memory/audit 表格补基础样式（此前裸 HTML 表）
- 路由 /models 双重定义沿用未动（待 P2-b 拆分时处理）

### Added（对话附件深化，2026-12-24）
- **P0 前端接线**：ChatView 上传分流图片/文档（pdf/docx/txt/md/csv）——文档走 `/chat/upload` document 分支回填 fileKeys；待发送文档 chips + 用户气泡文档标注；智能模式附件不进上下文（显式提示）
- **P1 解析强化**：注入预算 `chat.attachment.max-inject-chars`、扫描件阈值 `chat.attachment.min-pdf-text-chars`、页图上限 `chat.attachment.scan-pdf-max-pages` 运营可配；**扫描件 PDF 降级**（文本不足 → PDFBox 页图 → vision 链路）；解析失败/截断显式 disposition 上报（不再静默丢弃）
- **P2 抽取插件接口**：DocumentTextExtractor 接口 + DocumentParseLimits（Spring Bean 自动注册、按扩展名路由），内置 PDF/DOCX/PlainText(csv) 三实现迁出 DocumentParseService——新格式只需新增 Bean
- 测试：ConversationServiceDocumentTest 9 用例（含扫描件降级）、全量回归 512 全绿

### 回滚点
tag `pre-antd4-upgrade`（antd v4 升级前）；P2-b 拆分前另打 tag

### Refactored（P2-b，2026-12-23 晚）
- SettingsView 2218 行单文件→169 行外壳 + components/settings/Section* ×8（账户/模型/聊天/数据/插件/技能/记忆/审计），分区样式抽 views/settings/settings.css 全局复用；进入分区按需加载数据
- ChatView 2222→1955 行：会话侧栏抽为 components/chat/SessionSidebar.vue（列表/分组/重命名/派生/删除）；消息流与输入区仍留在 ChatView（耦合流式状态，待后续拆分）
- 版本 tag：v2.22.1 已打（pre-antd4-upgrade 已删除）

## [v2.22.0] - 2026-12-23（企业化前置结构改造：R-A 迁库 + R-B 权限点化 + TB4 越权矩阵 + R-C 前端三小件）

### Added
- **前置 A：工作流定义迁库（V2.22.0 R-A，enterprise 分支拉出前的结构改造）**：
  - 新表 workflow_definition（迁移 V23 + init.sql 双轨同步；id/name/graph_json/enabled/version/creator_id）
  - 存量导入：database/workflows/*.json 四个 demo 定义随迁移导入（幂等 ON CONFLICT），文件保留为只读种子
  - WorkflowDefinitionRegistry 改 DB 加载 + 写路径 reload() 缓存失效；**接口签名不变**（调用方零改动：WorkflowController/ScheduleExecutionService/ScheduleManageService）；**删除原 60s 定时轮询**
  - 定义 CRUD 端点（TA3）：GET/POST/DELETE /api/workflow/definitions、PUT /{id}/enabled/{0|1}（**仅 ADMIN**，SecurityConfig 收口 /api/workflow/definitions/**）
  - TA4 引用语义：有运行历史（workflow_runtime 引用）的定义禁删（409），无历史物理删除；启停为删除替代出口
  - 测试：新增 WorkflowDefinitionRegistryTest 8 用例（快照语义/非法行跳过/禁用不加载/禁删保护/写后重建）；全量回归 480 全绿（原基线 472 + 8）
### Added（R-B 批次，前置 B：权限点化）
- **权限点注册表（V2.22.0 R-B，arch-01 第二步提前）**：新表 sys_permission + sys_role_permission（迁移 V24 + init.sql 双轨；settings:manage / agent:definitions:manage / agent:approval:manage / knowledge:ops / evals:manage / trace:view / schedules:manage / workflow:definitions:manage 8 个种子权限点，ADMIN 角色授全部——行为零变化）
- @EnableMethodSecurity + @PreAuthorize("hasAuthority('key')") 收编既有 ADMIN 端点：10 个纯管理控制器类级注解（settings 系全部 / AgentDefinition / Evals / Trace / Schedule / PluginRegistry）+ 方法级（AgentToolController 三个审批端点 / KnowledgeBaseController 三运维端点 / WorkflowController 四个定义管理端点）
- CustomUserDetailsService 增加权限点 authority（ADMIN = 全部；其余按用户→角色→权限点；查询失败降级仅角色授权不阻断认证）
- 启动自检 PermissionRegistrySelfCheck：扫描全部 @RestController 的 @PreAuthorize key，未注册即 fail-fast（启动失败并提示缺哪几个 key）
- TB3 accessCodes 透出：/api/auth/me 与登录响应 data.user.accessCodes（ADMIN = 全部），新增 PermissionService；UserInfoView 新增 accessCodes 字段
- TB4 越权矩阵补齐（V2.17.3 第二批剩余，2026-12-23 并入）：AgentDefinition / AgentTool / McpServer / PluginRegistry / ToolRisk / AuditLog / LlmProvider / Schedule / SkillLibrary 9 控制器 @WebMvcTest + @EnableMethodSecurity 切片测试（权限点 200 / 缺权限点 403 / 匿名 401）；**新增 SecurityExceptionHandlerAdvice：@PreAuthorize 拒绝的 AccessDeniedException 显式映射 403**（修复方法级拒绝落入全局兑底 500 的语义降级——URL 前缀时代拒绝发生在过滤器层）；gewu-web pom 增 spring-security-test（test）；Authz 套件 50 用例全绿
### Added（R-C 前端三小件，随本版发版）
- **TC1 个人中心实页**：前端新增 ProfileView 替换 PlaceholderView（路由 /profile）；后端新增 GET /api/monitor/usage/self（本人口径按日用量 + 当日配额快照，服务端强制 userId=自己）；**数据面修复：/api/monitor/usage/report view=day 原为全平台聚合且对普通用户开放——非 ADMIN 强制本人口径**
- **TC2 路由权限收敛**：前端路由守卫单点化——requiresPermission meta + authStore.hasPermission(accessCodes)，替代手写 isAdmin；store 补 accessCodes/hasPermission（旧 admin 字段回退保留，兼容存量登录态）
- **TC3 监控入口收敛**：非 ADMIN 隐藏 /monitor 导航入口，MonitorView 管理员区块（stats 卡片/24h 分布/模型排行）按 isAdmin 条件渲染且不发起请求，消除「可见但 403」
- 前端清理：PlaceholderView 删除（被 ProfileView 替代）
- 测试：全量回归 **511 全绿**（原 484 + TB4 新增）
- 测试：CustomUserDetailsServiceRbacTest +3 用例（ADMIN 全量权限点 / 普通用户按角色链 / 权限点查询失败降级）；全量回归 484 全绿（原 481 + 3）

## [v2.21.4] - 2026-12-22

### Changed
- **CI Actions 版本升级（消 deprecated warning，非阻塞项提前处理）**：actions/checkout v4→v5、actions/setup-java v4→v5（ci.yml×2 + security-scan.yml）、github/codeql-action/upload-sarif v3→v4（2026-12 弃用线）；setup-node 保持 v4（当前无弃用通知）。全部 action tag 经 GitHub API 校验存在。

## [v2.21.3] - 2026-12-22

### Fixed
- **CI 修复（Trivy 门禁红，run #50989801566）：tomcat 10.1.59 → 10.1.62**——GHSA-hjgg-fgrg-v37h（Apache Tomcat RewriteValve [F]/[G]/[R] 规则匹配不终止处理，CRITICAL，2026-12-15 后新披露）影响区间 [10.1.20, 10.1.62)；maven central 已发布 10.1.62（maven-metadata 直查确认）。触发机制：V2.21.2 收口后 Trivy 聚合 DB 更新曝光新 CVE，docs-only 提交也触发全仓 fs 扫描。全量回归 472 全绿（JDK 17）。

## [v2.21.2] - 2026-12-18

### Changed
- **依赖扫描主门禁切换 Trivy（老板拍板，对标大厂实践）**：NVD API 自建库在 CI 结构性跑不通（#184-#190 七连红实证），阿里云等云端知识库需付费 → 主门禁切 **Trivy**（聚合 DB = NVD+GHSA+OSV 每日整库发布 ghcr.io，下载静态文件无 API 无限流）；CRITICAL+HIGH 阻断，SARIF 上传 Security tab，`.trivyignore` 误报白名单
- **dependency-check nightly 降级为可选深查**（`security-scan.yml`）：保留 Maven 依赖树级细粒度匹配供人工审计；失败只告警不红；⚠️ 已标注依赖下载限流问题（Maven Central 对 GH 共享出口 429 + NVD 全量拉取中途 429，含带 key）——逐夜重试收敛，不阻塞门禁
- 停跑 NVD 建库验证 run #4（202）

### Added
- `.trivyignore`（CVE 忽略白名单，含用法注释）
## [v2.21.1] - 2026-12-16

### Fixed
- **dependency-scan 基础设施链闭环（#188/#189 后记）**：NVD 全量拉取在 GH 共享出口上无法一次完成（匿名/带 key 均中途 429；插件页级无重试且失败不落库，actions/cache 断点续传不成立）。终态处置：推送 run 的扫描仅在 NVD 全量缓存就绪（cache-hit）后执行，未就绪跳过并提示；**新增独立 `security-scan.yml` nightly 工作流**逐夜重试建库（cron 02:30 北京），成功一次后推送 run 增量扫秒过、不再 429
- NVD_API_KEY（secret）保持注入；CVSS≥9 阻断语义不变
- **CVE 清零（六轮升级）**：Boot 3.2.4→3.5.16（跨线，6.1 EOL）、spring 6.2.19 / tomcat 10.1.59 / jackson 2.21.7 / netty 4.1.137 / bcprov 1.87 / guava 33.7.2-jre / postgresql 42.7.12 / minio 8.6.0 / pgvector-mcp 1.11.8-beta19——Trivy 首扫检出的全部 CRITICAL/HIGH（13 项）已修；豁免 5 条（Spring 7 批次 3 条修复在 7.0.9、snappy 2 条 DB 矛盾误报，均注明理由+2027-03 复评）；全量回归 472 全绿；CI #202 双绿

## [v2.21.0] - 2026-12-16

### Added
- **沙箱适配器补齐（C1.1）**：`TimeZoneSandboxAdapter`（父进程算时间+常量注入，与 datetime 同策略）、`SearchSandboxAdapter`（EXTERNAL 外呼不代打，直执行结果常量注入保持同源同果）——Runner 注册表达 4 个 adapter，新增零改核心类
- **审计查询界面（C2.3）**：SettingsView 新增审计日志区块（actor/action/targetType 筛选 + 结果表格），后端 `GET /api/settings/audit-logs`（ADMIN）已有，i18n zh/en 全量

### Changed
- **审计覆盖（C2.2）**：逐类核验六类 20 调用点全在；补真实缺口——用户密码变更新增 `user.password_change` 审计（detail 无密码值）；新增 AuditServiceC22Test 7 用例锚定掩码/旁路失败/截断语义
- **依赖扫描收紧（D5 兑现）**：CI dependency-check 从报告型改为 **CVSS≥9 阻断**（`failBuildOnCVSS=9`），报告 artifact 保留
- 不做记录：C1.2 通用 JS / C1.4 HTTP 适配器挂触发条件（MCP+Java SPI 已有补偿机制）；C3 容器级沙箱待 Docker 修复后评估
- 测试：全量回归 472 全绿（465 + 7 新用例）；前端构建通过

## [v2.20.0] - 2026-12-16

### Added
- **feat-02 工作流节点扩展第二批（V2.19.0 deferred 项兑现）**：
  - **classifier 节点**：`ClassifierNodeHandler`——LLM 分类路由，与 llm 节点同源 ChatModel 调用；categories 注入 prompt 强约束 + contains 归一防噪声，不可归入候选 fail-fast；输出供下游条件边 `{{nodeId}} == '类别'` 消费
  - **ifElse 节点**：`IfElseNodeHandler`——多分支路由器，cases 有序取第一条为真 + else 兜底；条件求值复用 `WorkflowGraph.evalCondition`（升 public，单一求值器防语义漂移）
- 设计不变式：路由统一走边条件，节点只产生分支值不改图遍历
- 测试：ClassifierNodeHandlerTest 8 + IfElseNodeHandlerTest 8；全量回归 465 全绿

## [v2.19.0] - 2026-12-16

### Added
- **feat-02 工作流节点扩展第一批（grilling 共识范围 1+2）**：
  - **tool 节点**：新增 `ToolNodeHandler`（type=tool）——工作流复用 `ToolRegistry.execute` **全语义**（风险分级/沙箱路由/直执行审计与 Agent 工具调用同源无旁路）；config `toolName` + `args` 对象模板（值经 ctx.render 渲染）或字符串模板整体渲染后解析；未注册/缺配置 fail-fast；`database/workflows/demo-tool.json` 示例
  - **变量系统升级**：`WorkflowContext.render` 新增 `{{nodeId.output.sub}}` 点分引用（首段命中节点槽位沿 Map 层级下探）；整键精确匹配优先兼容含点号旧键；未命中引用 WARN 诊断（合法性校验）
- Deferred：ifElse 增强/classifier（第二批）、循环/并行子图（触发条件）、可视化编辑器（另立项）、定义版本快照（候选）
- 测试：ToolNodeHandlerTest 7 + WorkflowContextVariablesTest 6；全量回归 449 全绿

## [v2.18.0] - 2026-12-16

### Added
- **feat-01 RAG 深度第一批（对标 FastGPT，grilling 共识范围 1+2+4）**：
  - **Query 扩展 multiQuery**：新增 `QueryExpansionService`（激活 chat 模型改写原问为 N 条查询，默认开/2 条，可配）；`AgentService.searchWithExpansion` 按 chunkId 合并去重（取最高分）、相似度排序、截回 topK；失败/关闭降级单路；评测门禁不接扩展保基线语义
  - **引用原文回查**：`GET /api/knowledge/quote/{chunkId}` 返回完整原文 + 文档名/序号（evidence quote 仅 160 字截断）；chunk 缺失 404、文档缺失容错
  - **分块工程化**：Markdown 表格原子块（不切散行列，超限整表独占）；token 口径聚合（CJK 1 字≈1 token、其余 4 字符≈1 token）
- 评测一致性测试补 CRLF/LF 归一化：本地工作区 CRLF 与 CI checkout LF 的换行差异不再污染 digest 锚定（误判的"重锚"已回滚——归一化后原 digest 8aed 在新分块算法下保持不变，语料为短单段无表格、算法输出等价）
- 测试：+14 用例（QE 6 / Quote 3 / Chunking 5）；全量回归 436 全绿

### Deferred（决策记录见 ROADMAP）
- feat-01 #3 标签/元数据过滤、#5 外部数据源、#6 集合级 ACL → 挂触发条件/并入 V3.0.0
- 存量文档重切重索引 → 候选池（重切需重解析+重嵌入）

## [v2.17.7] - 2026-12-15

### Added
- **feat-03 中期项四件套（对标 OpenClaw/RuoYi/FastGPT）**：
  - **M-8 记忆分层与溯源**：两档信任（manual=protected 防投毒 / auto 可演化），V22 迁移；auto 写入契约守卫 canAutoRewrite（protected 条目对 auto 流程只读，保守拒绝）；注入溯源标注（[preference·手动] / [preference·自动沉淀 MM-DD]）；三档 origin class + 信任权重挂触发条件
  - **M-9 MCP 健康熔断**：三态断路器（连续失败 3 次 OPEN / 快速失败 5 分钟冷却 / HALF-OPEN 探测恢复）；passthrough 接线（熔断期明确文案，不再超时长等）；手动重连重置
  - **M-10 上下文压缩增强**：toolCalls 轨迹入摘要 transcript（每消息 ≤3 次调用、输入 200 字、结果 400 字头尾保留）；prompt「关键工具结果」段强化
  - **M-7 steering 注入**：SteeringChannel 会话级注入队列；Agent 循环迭代间隙 drain（[用户中途补充] UserMessage + thought 事件）；控制器接线（run 进行中新消息注入确认而非并发新 run）；steered 消息同样落库
- ChatController 同步路径 clientMsgId 幂等补齐（V2.17.6 批）

### Tests
- 全量回归 422 全绿（417 + 5：SteeringChannelTest 5；M-8 6 / M-9 7 / M-10 3 随前批已计入）

## [v2.17.6] - 2026-12-15

### Security
- **越权矩阵第一批**（low-02 第二批 #4）：`LlmMonitorControllerAuthzTest` 5 用例（sec-07：ADMIN/普通用户/匿名三态 + /logs userId 强制改写 captor 验证）+ `ChatSessionControllerAuthzTest` 5 用例（sec-01+mid-06：owner/ADMIN/他人 403/未登录 401/不触达下游验证）；standalone MockMvc 路线（无 Testcontainers 依赖）
- **审批网关状态机回归** 6 用例：决策到达唤醒（approve/reject）+ 凭证清理、SSE 取消、超时（实例字段覆写 600ms，生产 3 分钟常量不动）、未知凭证 noop、rejectAndNotify 全链路
- **幂等键扩展**：同步路径 `/api/chat/message` 补齐 clientMsgId 去重（此前仅流式路径有，外部重放会双写 user 消息）；审批 approve/reject 幂等键（processedApprovals，重复调用不重复落库、批准/拒绝互斥首决策生效）
- **统一重试策略** `RetryPolicy`（指数退避 + full jitter + retryOn 瞬态判定；收敛散落重试实现）

### Fixed
- **C8 轻量版（记忆向量维度自由）**：`memory_entry.embedding` `vector(2048)` → 无 typmod `vector` + `dimension` 列（V21 迁移清存量向量标 pending）；检索按 query 维度过滤防混维 <=> 报错；启动恢复提交 pending 重算；完整拆表挂触发条件（见 ROADMAP 决策记录）
- **前端停止生成**：流式 fetch AbortController（api/chat.js signal 透传、store stopGeneration、ChatView 停止按钮、i18n 中英）；与后端 disposable.dispose() 配套（断开即停模型调用计费）
- **依赖安全**：前端 npm audit 15 项清零（vue-i18n 11.5.0 / vite 8.4.3 / plugin-vue 6.1.1 / axios 1.22.0 等；干净 npm ci + build 验证）
- **CI**：恢复被覆盖的成熟 ci.yml（评测门禁 + 依赖扫描 + 前端构建）并合并全量单测步；dependency-check 改 maven 插件（报告产出，0 漏洞）；admin 种子密码自洽修复（注释+hash 配对）

### Tests
- 全量回归 409 全绿（common 12 / web 389 / security 8；2 既有 skipped）

## [v2.17.5] - 2026-12-14

### Added
- **feat-03 Agent 运行时健壮性（对标 OpenClaw，第一批）**：
  - **F1 工具循环守卫**：同工具同参数重复调用第 3 次向模型注入跳出提示、第 20 次终止 turn（防死循环烧 token）；与 `maxIterations`（turn 级硬上界）并存不重叠
  - **F2 审批后参数绑定校验**（强化挂起式审批网关）：审批通过执行前比对快照（toolCallId/toolName/params），漂移即拒 + 审计留档 agent.approval_param_drift；快照缺失/无 params 保守拒绝（fail-closed）——落地 AI/LLM 攻击面「动作确认绑定」防线
  - **F3 子代理工具面核实**：已走 agent 定义白名单（V2.11.0 R3/T3.1 交集过滤，派发同步生效），无需改造
- 新增 `ApprovalSnapshotDriftTest` 6 用例（一致放行/参数漂移/工具漂移/callId 漂移/快照缺失/无 params，全 fail-closed）
- `TRUST-MODEL.md` 「动作确认绑定」条目更新为已防护

### Tests
- 全量回归 370 全绿（364 + 6，2 既有 skipped）

## [v2.17.4] - 2026-12-14

### Added
- **arch-02 信任边界与单实例语义声明**（纯文档）：新增 `docs/TRUST-MODEL.md`——九类输入信任分级（含防线锚点）、密钥边界明示、九组件水平扩容禁区清单与升级路径排序；DEPLOY/ARCHITECTURE 双向链接；无代码变更

## [v2.17.3] - 2026-12-14

### Tests
- **安全关键路径测试保护（low-02 第一批）**：
  - `JwtAuthenticationFilterTest` 5 用例：有效认证建立 / 无效签名匿名 / refresh 冒充 access 拒绝（sec-04 联动）/ DB 行失效联动（登出改密）/ 无头匿名通过
  - `UsageQuotaServiceCheckQuotaTest` 5 用例：Redis 快路径 429 / DB 回源 429 并回填 / 未超限放行 / 配额开关关闭 / 匿名放行（sec-06/mid-06 闸门本体）
- **CI 门禁骨架**：`.github/workflows/ci.yml`（JDK 17 mvn test；前端为指向 gewu-web 独立仓的占位 job）
- 全量回归 364 全绿；MockMvc 越权矩阵（需 Testcontainers 基建）与审批网关状态机列第二批

## [v2.17.2] - 2026-12-14

### Fixed
- **low-01 低危杂项第一批（A 组 5 条 + B7/B13 + C12）**：
  - **A2 zip 炸弹防护**：`DocumentParseService` 解析上限——PDF ≤500 页、DOCX/纯文本解压后 ≤5M 字符、明文流 60MB 硬上限
  - **A3 SysToken 改存 SHA-256 哈希**：V20 迁移回填存量明文；saveToken/校验/登出/refresh 全链路哈希比对（存量 token 需重新登录一次）
  - **A4 历史消息图片可访问**：`getMessagesBySessionId` 返回前对 object key 二次预签名（兼容历史 http URL；单项失败降级原值）——修复旧对话图片 403
  - **A5 压缩两阶段写原子化**：摘要+压缩标记+时间线 marker 拆入 `@Transactional applyCompactWrites`（@Lazy selfProxy 规避自调用；LLM 调用仍在事务外）
  - **A6 删库级联清理补全**：`deleteLibrary` 复用 `deleteDocument` 语义（物理清 chunk/向量 + 软删文档 + 删 MinIO 对象）
  - **B7 嵌入模型 is_active**：候选端点仅激活行；库级解析停用视同失效降级 bm25-only
  - **B13 向量 SQL `${dimension}` 白名单**：`requireSafeDimension`（1–16000）两处调用入口收敛
  - **C12 文档口径校准**：README 中英实测更新（25 表/62 测试类/120 端点）
- B1 stream-status 经核实已过时（V2.13.1 已接通全链路）；C1 与 P0/sec-09 重复（已修）；C8（memory_entry 向量分离）拆独立版本；C10/C11 需决策
- Tests：全量回归 362 全绿
## [v2.17.1] - 2026-12-14

### Fixed
- **flaky 测试根治（JWT exp 秒级 floor 消除）**：`JwtUtil` 引入可注入 `Clock`（默认系统时钟，Spring 零配置；`setClock` 供测试），`doGenerateToken` 与 `isTokenExpired` 统一走注入时钟——exp 单位仍守 JWT 规范秒，变化的是时间源。`refreshTokenOutlivesAccessToken` 断言由容差区间改为精确 `6×86400`；新增固定时钟精确时间戳、时钟推进过期判定 2 用例。验收：全量回归 362 全绿（354 + 8）+ security 模块连跑 100 次 0 失败
## [v2.17.0] - 2026-12-14

### Security
- **P0 安全加固（竞品对标审计产出，9 项高危修复）**：
  - **sec-01 会话 IDOR**：`/api/chat/message`、`/api/chat/message/stream`、`/api/agent/chat/stream` 携带 `sessionId` 时强制 `ensureAccessible`（owner 或 admin），封堵读写他人会话
  - **sec-02 存储型 XSS**：前端新增 `src/utils/markdown.js`（marked + DOMPurify）统一净化渲染，ChatView/AgentView/PromptView 移除裸 `marked.parse + v-html`；新增依赖 `dompurify@^3.5.1`
  - **sec-03 密钥静默回退**：`GewuCrypto` prod profile 下 `GEWU_ENCRYPT_KEY` 缺失 fail-fast；两个 compose 文件 `:?` 强制注入；开发环境回退保留强告警
  - **sec-04 JWT**：access/refresh 增加 `typ` claim 并双向校验（认证过滤器要求 access、refresh 端点要求 refresh + DB 行 status/未过期）；登出同时失效 refresh；`selectDeviceIdByRefreshToken` 仅查有效行
  - **sec-05 越权配置**：`POST /api/chat/model`（全局模型切换）仅 ADMIN
  - **sec-06 配额绕过**：`/api/prompt/execute`、`POST /api/workflow/{id}/run` 补 `checkQuota`；Prompt create/rollback 仅 ADMIN
  - **sec-07 日志泄露**：监控 stats/models 与跨用户报表仅 ADMIN；`/logs` 非 ADMIN 服务端强制 `userId=自己`
  - **sec-08 知识库越权**：删文档/改库/清绑/删库/向库上传均校验创建人或 ADMIN
  - **sec-09 改密与口令**：改密后 `invalidateAllByUserId` 全端下线；注册/改密统一强度校验（≥8 位且含字母数字）；修复 `refresh_expires_at` 误取 access 过期时间的 bug

### Changed
- `workflow_runtime` 增 `triggered_by`（V17 迁移 + init.sql 同步）：运行历史按用户隔离，NULL 历史行仅 ADMIN 可见
- `docs/ARCHITECTURE.md` 安全模型节新增「P0 安全加固」小节；`docs/API.md` 端点权限说明同步；`docs/DEPLOY.md` 密钥必配项更新

### Tests
- 新增 `JwtUtilTokenTypeTest` 6 用例（typ 双向校验/access 冒充 refresh 拒绝/篡改拒绝）；全仓 353 全绿（347 + 6）

### Tests
- 修复 `refreshTokenOutlivesAccessToken` flaky：`exp` 为秒级 floor 截断，两次签发跨秒边界时 refresh−access 恒 ≥ 精确 6d 且可能 +1s，容差区间由 `[6d−1, 6d]` 修正为 `[6d, 6d+1]`
- P1 批次回归复验（2026-12-14，JDK 17 + Maven 3.9.4）：全仓 366 全绿（347 + 6 security + 6 common 状态码映射 + 7 RBAC 双轨，另 2 既有 skipped）
- 新增 `GlobalExceptionHandlerHttpStatusTest` 6 用例（4xx/5xx 直传 / 非法与 2xx code 回落 500 / 400 映射 / 500 不泄内部信息）
- 新增 `CustomUserDetailsServiceRbacTest` 7 用例（名单管理员 / 普通用户 / DB 叠加 / 去重 / **DB 失败降级不阻断认证** / 脏 code 过滤 / 未知用户）

### Security
- **P1 可靠性/架构加固（竞品对标审计产出，7 项修复）**：
  - **mid-01 审批等待忙轮询**：`AgentApprovalWaiter.waitDecision` 从 200ms 自旋改为 `future.get` 事件唤醒 + 独立看护线程（心跳/超时/取消检测）；SSE 流式端点补 `disposable.dispose()` 挂接 onCompletion/onTimeout/onError（客户端断开即停止模型调用计费）
  - **mid-02 索引孤儿任务**：新增 `KnowledgeIndexRecovery`（启动恢复 processing→failed + 每 10 分钟巡检超 30 分钟孤儿）；索引线程池拒绝策略 CallerRuns→Abort + `tryProcessDocumentAsync` 队列满转 failed；处理失败清理半写 chunk
  - **mid-03 向量重复行**：`document_chunk_vector` 唯一约束 `(chunk_id, model_id)`（V19 迁移 + init.sql 同步，历史重复先清理）；`insertVector` 改 `ON CONFLICT DO UPDATE`；重嵌入完成后幂等补建分维度 HNSW 索引
  - **mid-04 事务/并发**：`sendTextMessage` 移除方法级事务（LLM 调用不再占用连接池）；模型配置表 copy-on-write（volatile + ConcurrentHashMap 快照）；`WorkflowDefinitionRegistry` 改不可变快照（启动 + 60s 定时刷新）；任务恢复扩至 queued 行 + 每 5 分钟巡检 stale 任务
  - **mid-05 日志与状态码**：全局异常处理器返回真实 HTTP 状态码（body 仍 R 结构）；日志 DEBUG→INFO、MyBatis SQL 日志走 Slf4j 门控；embedding 关闭请求/响应日志（PII 防泄露）
  - **mid-06 权限收敛**：`/api/agent/tools` 要求认证（原公开）；`/api/agent/approval/pending` 仅 ADMIN；`/session/{id}/stats` 补归属闸门

### Added
- **arch-01 第一步 RBAC 双轨**：新增 `sys_role`/`sys_user_role` 两表（V18 迁移 + init.sql 同步，ADMIN/USER 种子）；`CustomUserDetailsService` 叠加 DB 显式角色授予（名单制 `AdminAccounts` 保持兼容，DB 查询失败降级名单制）
- 新增 `ClientIpResolver`（X-Forwarded-For 可信代理门控）：限流/审计/登录三处 IP 解析统一收敛，默认 `gewu.security.trust-forwarded-for=false` 取 remoteAddr，部署在可信反代后显式开启

### Changed
- `GlobalExceptionHandler` 全部返回 `ResponseEntity`：HTTP 状态码即业务 code（401/403/404/429 直传），前端 `response.status === 401` 判断自此真正生效

## [v2.16.0] - 2026-12-09

### Added
- **引证防线三件套（对标 ALCE/Anthropic/LlamaIndex 四段式引证管线的差距补齐）**：
  ① **越界引用剥离**——回答完成落库前 `stripOutOfRangeCitations`：正文 `[n]` 中 n > 实际证据数的引用剥除（无证据时全剥），防模型幻觉引用指向不存在的证据条目；Markdown 链接内 `[n]` 不受影响（与渲染层语义对齐）；同步落库（用户刷新后看到的仍是干净文本）
  ② **错引轻量验证置信**——证据卡携带 `verifiedConfidence`（high/low）：rerank 分 ≥0.3（cross-encoder 强信号）或相似分 ≥ 门槛+0.05 判 high，否则 low；前端溯源栏/引证索引对 low 证据展示「待验证」徽标（提示而非阻断）
  ③ **引证门槛弹性**——`AgentConfig.citationGate`（Agent 级覆写，null=全局默认 0.55）：绝对阈值在不同 embedding 模型下分数分布漂移（BGE 类集中在 0.5~0.65），支持按库校准；两路证据（库级绑定/纯文档绑定）统一生效
- **会话标题自动升级（T1/T2/T3，grilling 六问共识）**：新会话首条 exchange 时后端写占位名（首条用户消息前 12 码点，按码点截断不切 emoji，空回退 'New Session'）——用户发送瞬间会话列表即显示有意义名字，取代原前端硬编码 PATCH 'New Session'；首条回复成功完成后异步用 LLM（会话自身模型，10s 超时）生成 ≤12 字标题，清洗（strip 引号/书名号/"标题："前缀/末尾标点，20 字符保险丝）后 CAS 升级（`UPDATE ... WHERE remark = 占位名`——防覆盖手动改名 + 防重复生成，无需标记列）；失败/超时静默保留占位名，不重试、不阻塞回复流
- **前端标题升级延迟刷新（T4）**：首条回复 done 事件后约 6s 单次 force 刷新会话列表（复用 loadSessions 去重闸门，组件卸载取消）；切会话/发下一条/重进页面均有现成刷新兜底，不做 SSE 推送
- Agent 子代理内部工作会话不参与标题升级（工作型会话无需用户友好标题，业界口径）

### Changed
- `ChatSessionService` 新增 `buildPlaceholderTitle`/`sanitizeLlmTitle`/`upgradeTitleIfPlaceholder`；`ConversationService` 流式入口写占位名 + saveExchangeAndStats 汇合点触发升级（sync/stream 两路覆盖）
- `AgentService` 新增 `stripOutOfRangeCitations`/`citationConfidence`；`AgentConfig` 新增 `citationGate`；NLI/LLM-as-judge 全量引证校验列 ROADMAP 候选（轻量 rerank 方案先行）

### Tests
- 新增 12 用例（341 全绿）：占位名截断/码点安全/空回退 ×5、CAS 命中/防覆盖/WHERE 锚点 ×3、标题清洗 ×4
- 新增引证防线用例（347 全绿）：`CitationSanitizeTest` 越界剥离/界内保留/无证据全剥/链接排除/两位数/null 安全 ×6

## [v2.15.0] - 2026-12-08

### Added
- **向量存储分离（V2.15.0 R1）**：新表 `document_chunk_vector`（独立向量表，embedding 无固定维度 → 多维度/多模型天然并存；chunk FK ON DELETE CASCADE / library_id 冗余归属列 / dimension / model_id 行级标记）；V16 迁移存量向量搬移（`model_id='legacy-global'`），旧列双轨保留（V17 清理）；init.sql 双轨同步
- **库级 embedding 绑定（V2.15.0 R2）**：`knowledge_library.embedding_provider_id`（可空 FK → llm_provider，ON DELETE SET NULL=回退全局默认，向后兼容零强制）；建库/编辑表单透出向量模型选择 + 候选端点 `GET /api/knowledgeLibrary/embedding-providers`（无密钥字段）；`KnowledgeIndexingService` 写入按文档所属库解析向量模型（库配置 → 库的；未配置 → 全局默认；失效 → bm25-only 降级，语义不变）；向量统一写新向量表（1024 维冗余双写旧列防 typmod 溢出）
- **检索按库分组（V2.15.0 R3）**：`hybridSearchInLibraries` 向量路按库的向量模型分组——分组键 = 模型而非库（T3.2：同模型多库只 embed 一次）；每组 SQL 显式携带 `dimension = ?` + `model_id IN (...)` 谓词（T1.3：防分维度部分 HNSW 索引静默退化为 Seq Scan），全局默认组同时接纳 `legacy-global` 迁移存量向量（防旧向量静默不可召回）；绝对阈值按组独立施加不跨组直比（T3.3）；检索命中结果透出 `modelId`/`dimension` 可观测字段（T3.4）；SQL 统一收敛在 `mapper/knowledge/DocumentChunkVectorMapper.xml`（阿里 Java 规范）
- **整库重嵌入（V2.15.0 R4/T2.4）**：`LibraryReEmbeddingService` + `POST /api/knowledge/libraries/{kbId}/reembed`（仅 ADMIN）——库切换向量模型触发整库重嵌入；承诺口径（2026-12-08 行业调研降级）：非原子切换、进度可查（重嵌入期间旧模型向量照常可检索，model_id 行级共存）；blue/green 影子读列为后续候选；维度漂移前置拦截（T4.3：目标模型已生成向量维度 ≠ 当前输出维度时拒绝，换模型维度差异为正常场景不拦截）
- **防御（V2.15.0 R4）**：库级模型失效 → 写入侧降级 bm25-only、检索侧该库向量路空集 BM25 照常（T4.1）；换模型重嵌入失败断点续跑（按文档 model_id 行级标记粒度，T4.2）；维度失配前置拦截（T4.3）；**文档级检索（Agent 纯文档绑定 `searchByDocument`）同步迁移到新向量表**——非 1024 维模型的库不再因旧列为空而漏召回（复核修复）

### Tests
- 新增 13 用例（基线 313 → 326 全绿）：`HybridSearchGroupingTest`（分组 embed 合并/异模型/维度谓词携带/失效降级/空集/legacy 兼容 ×7）、`LibraryEmbeddingModelResolutionTest`（按库解析三分支 ×3）、`LibraryReEmbeddingServiceTest`（断点续跑幂等/标记落库 ×3）

### Changed
- **Mapper SQL 全量 XML 化（阿里 Java 规范）**：存量 7 个 Mapper（SysToken/ChatMessage/ChatSession/TokenUsage/DocumentChunk/MemoryEntry/LlmCallLog）的 `@Select/@Insert/@Update/@Delete` 注解 SQL 全部迁移到 `resources/mapper/**/*Mapper.xml`，Java 接口仅保留签名；全仓 `grep` 确认无注解 SQL 残留

### Fixed
- **V15 迁移 seed 顺序**：原脚本在存量文档回填 `kb_id='default'` 并加 FK 之前才 seed `knowledge_library` 行，全新库上 FK 校验必然失败（SQL State 23503，冒烟实测）；调整为 seed INSERT 先行 → 回填 → 加 NOT NULL + FK（幂等保留）
- **V16 迁移索引两处 Docker 冒烟修复**：① DO 块 FOR-IN 游标在目标表未关闭时同会话 CREATE INDEX 同表报 "being used by active queries in this session"（本地烟测库向量行为空未暴露，Docker 库 52 条存量 1024 维触发）——改为先收集维度数组、关游标再建索引；② pgvector HNSW 裸列索引要求固定维度 typmod，无固定维度 embedding 列报 "column does not have dimensions"——索引改为表达式形式 `(embedding::vector(N)) vector_cosine_ops WHERE dimension = N`，检索 XML 同步携带完全相同的表达式 `embedding::vector(${dimension})`（int 参数无注入面）；gewu-init.sql 双轨同步

## [v2.14.0] - 2026-12-07

### Added
- **知识库多库隔离（V2.14.0 R1/R3）**：新表 `knowledge_library`（id TEXT 业务键：seed `default`/`evals`，用户建库 UUID）+ `knowledge_document.kb_id`（NOT NULL+FK，V15 存量回填默认库）；库生命周期端点 `/api/knowledgeLibrary`（CRUD + 级联软删，默认库/评测库删除保护）
- **多库检索主入口**：`hybridSearchInLibraries(query, kbIds, topK, thresholdOverride)` + Mapper `searchSimilarInLibraries`/`searchBm25InLibraries`（`kd.kb_id IN`，JOIN 兜底）；Agent 库级绑定多库时一次联合检索替代逐文档循环
- **Agent 绑定语义强化（R2）**：`config.knowledgeBaseIds` 指向真实库实体可多选；`config.ragSimilarityThreshold`（Agent 级相似度阈值，null=全局）；`resolveModel` 绑定模型失效回退激活模型+WARN 告警（原硬断裂消除）
- **评测资产分库（R4）**：V15 seed 评测库 `evals`；bootstrap_corpus.ps1 清点/上传/轮询三处限定评测库；evals 五个检索点走库级检索；黄金集新增跨库不串 case（retrieval 109 / answer 53 条，新语料《格物平台多库隔离边界说明.md》）

### Changed
- **语义切换红线**：检索不再支持"全库检索"——未传库列表 = 不注入（空集）；`"default"` 特判/全库聚合逻辑删除；工作流 knowledgeRetrieval 节点新增 `config.kbIds`（缺省=默认库）
- WorkflowNodeDef 新增 `cfgStringList`（kbIds JSON 数组读取）

### Docs
- API.md：知识库实体端点表 + search/upload/documents kbId 参数
- ARCHITECTURE.md：多库组织结构段（V2.14.0 落地口径 + V2.15.0 指针）
- DEPLOY.md：V15 迁移小节（存量语料库迁移指引）
- docs/plan/V2.14.0-PLAN.md（十问拷问共识方案）/ V2.15.0-PLAN.md（向量存储分离立项）/ ROADMAP 取舍表 4 行增补

### Test
- 全量回归 313/313（基线 311 + 新增 KnowledgeLibraryServiceTest 6 / ResolveLibraryDocumentIdsTest 4 / ResolveModelFallbackTest 3）


### Fixed
- **插件安装语义**：由「连接成功才登记」改为「登记 + 尽力连接」，占位端点不再阻塞安装；返回 `connected` 标记供前端区分提示
- **公共 Skill 库**：容器化部署下扫描目录不存在（宿主机路径硬编码），改为宿主机目录只读挂载至 `/app/skills` + `GEWU_SKILLS_DIR` 注入
- **对话限流**：只读 GET 不再消耗对话令牌桶（此前一次页面加载即耗尽容量 10）
- **模型 Key 链路**：compose 补 `VOLC_API_KEY` 透传，修复 `llm_provider` seed 跳过导致对话 `AuthenticationError`
- **设置页布局**：修正模板 `</div>` 提前闭合致「插件仓库/公共 Skill」脱离滚动容器（表现为内容区塌陷、区块固定）
- **设置页样式**：补全 `.btn-sm`/`.td-actions` 等缺失样式；插件表单字段卡片化；Skill 清单渲染
- **知识库页空白**：补 `computed` 导入
- **新增插件报错**：补 `createPlugin` 导入

### Changed
- 品牌视觉对齐 FastGPT 设计语言：`--accent` → `#3370FF`，渐变收敛 12 处
- 数据库名全面统一为 `gewu`（本机与部署一致），`gewu-init.sql` 头部重建（品牌化 + 补建库步骤 + 双轨维护约定）
- 清除源码注释中 `java-ai-native` 溯源引用（95 文件）

### Docs
- 新增 `docs/plan/V2.7.0-PLAN.md`（UI 设计系统化 + 部署形态复盘 + 18 项问题清单）
- 新增 `docs/decisions/0002-部署形态评估.md`（容器化合理性评估）

## [v2.13.2] - 2026-12-04

> 补录（2026-12-11）：V2.7.0~V2.13.2 段落以 git tag 注释 + 各 `V2.x-PLAN.md` + git log 为真相来源补写。

### Fixed
- **RAG 证据持久化**——evidence 随 assistant 消息落库（chat_message 新增 evidence jsonb，流式落库写入 + 前端历史归一化解析），修复刷新后溯源面板「暂无溯源数据」
- **生成中状态可观测**——StreamProgressService + `/stream-status` 端点 + 前端轮询，刷新后「正在生成」占位替代误导性 typing 点
- **UI 统一批次（前端）**——a-button 全站迁移至统一 token 按钮体系（残留 0）、暗色主题可读性根修复（文本颜色继承链 + 全站重推演）、图标语义色扫边、监控页柱状图 transform scaleY + aria 标签、可达性门禁清零

## [v2.13.1] - 2026-12-03

### Fixed
- **对话链路三修复**——流式双写 user、长回答回复截断（maxTokens 4096）、空回复可观测（empty_reply 埋点）
- **派发挂父亲子化**——调度/派发场景会话父子关系原子化
- standalone NEWAPI_API_KEY 透传

## [v2.13.0] - 2026-12-01

### Added
- **评测体系强化（对标行业水准）**——answer 层基线补录：meanPointRecall 0.9679（NewAPI glm-5.3-flash × judge 双指标全量跑批 52 case，绝对水位 0.7 通过）；此前 0.6122 确认为火山配额伪影（SetLimitExceeded 异常按空计分）
- CI 门禁收接 pgvector service

## [v2.12.2] - 2026-11-13

### Fixed
- **BM25 召回 OR 降级补丁**——BM25 全 AND 语义下长查询任一分词不在语料分词集即整句零命中；改为 OR 召回补位
- **构建卫生**——target/classes 被运行期 CGLIB 代理类 AOT 产物污染随 jar 打包致注入 NPE（清污染重打包 + 镜像重建，回答评测 0.0417 → 0.1181）

## [v2.12.1] - 2026-11-12

### Added
- 评测基建容器化支撑 + NewAPI 模型接入（OpenAI 兼容，apiKey 走 env 不落明文）；.env.example 同步
- V3.0.0-PLAN R8 对齐项

### Fixed
- docker-compose database/evals 只读挂载进容器（修复评测端点 500「未找到 database/evals」）；NEWAPI_API_KEY / LANGCHAIN4J_ACTIVE_MODEL env 透传

## [v2.12.0] - 2026-11-11

### Added
- **评测门禁与可观测贯通**——R2 轮次 runId 贯穿（task_runtime 留档 queued→终态，runId 串联）
- **R5 agent_message 调度载荷真实接入（无人值守安全语义）**——ScheduleExecutionService 占位替换为真实执行（creator_id→userId，查无 failed 留档绝不静默）；payloadRef JSON 校验；无既有会话创建临时子会话（parent_session_id=schedule:{id}）
- DispatchContext.unattended + ToolApprovalGateway.UNATTENDED_SKIPPED——审批类工具（含 DANGEROUS 兑底）自动跳过并 audit（agent.unattended_tool_skipped），绝不挂死；手动 chat 链路审批语义零改变
- token 消耗归属调度创建者（parentUserId 贯通）；API / ARCHITECTURE 同步（R4+R5 两批次契约）
- 新增 11 例（调度执行/审批跳过/派发归属/要点匹配/黄金门禁），全量 260/260 全绿

## [v2.11.0] - 2026-11-08

### Added
- **无人值守运行与记忆**——调度器主循环与孤儿恢复、记忆条目（MemoryEntry）读写链路、异步任务派发与生命周期事件

### Fixed
- 冒烟修复两处多构造器 Bean 装配失败——AsyncTaskDispatcher / ScheduleService 双构造器无 @Autowired，Spring 回退找无参构造失败致容器启动崩溃循环（单测全绿但装配期缺陷只有真启动才暴露）；全仓扫描确认无第三处同类隐患；全量 212/212 全绿，容器启动 healthy

## [v2.10.0] - 2026-11-06

### Added
- **R1 子 Agent 生命周期进度事件**——SubAgentLifecyclePublisher：四态生命周期事件（started/running/completed/failed）按 parentSessionId 发布，经主会话 SSE 直达前端（对标外部成熟平台子代理进度机制，借位事件模型，不倬持久化注册表）
- R2 混合召回收尾

## [v2.9.1] - 2026-11-04

### Added
- **RAG 证据详情与 run 轨迹摘要透出（SSE 契约补最后一公里）**——AgentStreamResponse 新增 evidence 数组（chunkId/docName/quote 截断/score/rerankScore）；rag 事件附 run 摘要（retrieveMs 实测 + steps[]，只列实际走过的步骤）；契约兼容（rag(hits) 原签名保留）；全量 138/138 全绿，浏览器实测右侧栏证据卡 + 运行轨迹/卷尾引证索引全部点亮

## [v2.9.0] - 2026-11-04

### Added
- **检索增强与编排能力补齐**——工作流定义目录挂载（compose 挂载 database/workflows，容器内 WorkflowDefinitionRegistry 加载 3 个 demo 定义）；V6 真库迁移 demo 工作流端到端冒烟验证

## [v2.8.1] - 2026-11-03

### Added
- 派生子会话级联删除（强绑定修复）
- 新建会话交互优化（pending 惰性创建，替代情况性创建 New Session 默认名）

## [v2.8.0] - 2026-11-03

### Added
- **三大能力域优化（Skill / 插件 / Agent）**——R1 Skill 渐进披露 + R2 会话压缩接入 Agent 链路 + R3 插件健康状态机 + R4 子代理并行派发 + P17 Skill 详情预览 + T2.3/T4.3 收口

## [v2.7.0] - 2026-11-02

### Added
- **UI 设计系统化**——色阶/阴影/圆角/字号刻度 + 品牌收口
- 部署边界契约 + 暗色模式 + 多设备登录 + Skill 目录监听与双路径 + 插件健康状态机

## [v2.6.0] - 2026-11-05

### Added
- **国际化（i18n）**: 前端整体双语化——vue-i18n@9 基建（组合式 + globalInjection）、
  语言包 zh-CN/en-US 按模块组织（nav/common/header/login/model/approval/placeholder/
  reasoning/promptView/knowledge/monitor/chat），浏览器语言自动探测 + localStorage 持久化，
  AntD ConfigProvider 组件库随语言切换，头部语言切换器（中 / EN）
- **英文版文档**: 后端仓库 README.en.md（157 行，与中文版逐节对应）+
  前端仓库 README.en.md（功能全景/技术栈/Quick Start/项目结构），双仓库顶部互设语言切换链接

### Migrated
- 视图文案迁移到 $t()（分五子批，每批构建验证）：ModelView/ApprovalCard/PlaceholderView/
  ReasoningTimeline（3a，45 行）→ PromptView/KnowledgeView（3b，122 行）→ MonitorView（3c，45 行）
  → ChatView（3c-Chat，128 行，`63d45db`）→ AgentView/SettingsView（3d，304 行，`d3ad84b`）
- 语言包 agent/settings 模块注入（终态 570/570 键级对称）；agent/settings 269 键全消费，
  注入预设孤儿键清理 22 个
- SettingsView tabs（categories）数组 computed 化，语言热切换生效
- script 区错误消息统一改用组合式 t()（$t 仅模板可用）

### Fixed
- MinioFileStorage 双构造器致 Spring 启动失败（冒烟实测发现）：主构造器加 @Autowired
- DEPLOY.md 模式 B 构建命令为 bash 语法（PowerShell 报错）：补双语法对照与 FAQ Q8/Q9
- CI 持续失败（每次推送均报错）：前端 setup-node 缺 cache-dependency-path（子目录检出陷阱）、
  后端 dependency-check --failOnCVSS 9 与「报告型不阻断」注释矛盾；
  修复过程中引入的 env 缩进错误亦已归位
- docker/jar/README 与 docker/README 职责重叠：收敛为短指针

### Docs
- DEPLOY.md 补「文件存储 MinIO」小节与架构图更新（V2.5.0 收尾）
- 数据库双轨契约（init.sql 全量快照 + migrations 增量）写入 ARCHITECTURE/DEPLOY
- CHANGELOG 补 v2.2.0~v2.5.0 段；文档用语规范（中性表述）写入 AGENTS.md

## [v2.5.0] - 2026-11-04

### Added
- **M1 图片对话（多模态）**: `/api/chat/upload` 图片上传端点（jpg/jpeg/png/webp/gif，≤10MB，扩展名白名单 + MIME 前缀双保险）；多模态消息链路消费（`buildUserMessage` 构造 TextContent+ImageContent 混合消息，图片经 FileStorage 读取后以 base64 传入模型——云端视觉模型无法访问自部署 MinIO，故不能传 URL）；图片能力门禁（纯文本模型发图返回 400 可读提示，Provider 新增 `capability` 字段，安全默认 text）；前端 Ctrl+V 粘贴直入输入框 + 附件按钮 + 待发送预览条 + 气泡缩略图渲染
- **M1.1.1 文件存储统一 MinIO**: `FileStorage` 抽象 + MinIO 实现（S3 兼容，双 client 设计——内网操作端点与对外预签名端点分离，适配容器部署拓扑）；知识库三消费点（上传/删除/解析读流）迁离本地磁盘，库表仅存 object key；compose 新增 `gewu-minio` 服务与数据卷；存量 `uploads/` 不自动迁移（删除安全降级，重解析需手工 `mc mirror`）
- **M2 对话内文件解析**: pdf/docx/txt/md 上传 → 复用 DocumentParseService 全文抽取 → 注入本次对话上下文（预算 20000 字符截断；**不进向量库、不产生 KnowledgeDocument**，与 RAG 明确分工：临时阅读 vs 长期沉淀）；单文档失败跳过不阻断对话
- **E1 评测确定性约束**（2c45ab4）: 评测执行器强制 `temperature=0` + 固定 `seed=42`（EVAL_TEMPERATURE / EVAL_SEED 可覆盖）；报告输出可复现元信息；基线文件化（EVAL_BASELINE_OUT 写出 / BASELINE_FILE 对比，回退即失败——已用篡改基线反向验证）
- **E2 数据流与最小化声明**: README「数据流向与隐私」章节（存本地 / 凭据不出机 / 无遥测）+「如何自行核对」三条独立验证路径；经全仓库扫描核实无遥测/崩溃上报/版本检查代码

### Changed
- `/upload` 按扩展名分流：图片返回预签名 URL；文档返回 `{ key, url, name }`
- ChatRequest 新增 `imageKeys` / `fileKeys`（object key，后端消费）；`imageUrls` 保留为前端展示用
- sendTextMessage / streamTextMessage 新增含附件参数的重载（旧签名保留委托，向后兼容）
- 移除「多模态模式预留中，本次按文本模式处理」日志（M1 上线后已不成立）

### Docs
- DEPLOY.md 新增「文件存储 MinIO」小节；架构图更新（minio 容器 + Redis 链路）
- API.md 重写多模态与文档附件说明（三字段语义 + 能力门禁要求）
- ARCHITECTURE.md 补 `infrastructure/storage` 分层；新建 AGENTS.md（项目级代理约定）
- ROADMAP/V2.5.0-PLAN 全程同步；文档用语按规范统一中性表述

## [v2.4.0] - 2026-11-02

### Added
- **C1 Sandbox adapter registry**: `SandboxAdapter` interface (toolName / risk / prepare / normalized); `SandboxRunner` now builds a registry from constructor-injected `List<SandboxAdapter>` and dispatches by lookup — **adding a sandbox-capable tool no longer requires touching Runner**. `CalculatorSandboxAdapter` (migrated logic) + `DateTimeSandboxAdapter` (second adapter proving the extension point)
- **C2 Audit logging**: `audit_log` table (init.sql source of truth + Flyway `V3`) with `AuditService` / `AuditLogMapper` / `GET /api/settings/audit-logs`; covers agent definition CRUD & enable/disable, model provider & secret changes, plugin create/install/uninstall/delete, tool risk changes, session & group cleanup
- **C3 Container sandbox evaluation**: decision document concluding **defer** (no usable container runtime on the build host; process-level sandbox already covers the current threat surface). Trigger conditions documented

### Fixed
- `runTool` input validation order was inverted (validation ran inside the "missing argument" branch, so illegal expressions could bypass it) — corrected during adapter migration
- Plugin `create` endpoint was missing audit instrumentation (found only by end-to-end testing, not by compile or unit tests)
- `LlmProviderController.update` lost its `request` parameter when a multi-line signature was rewritten

### Security
- Audit `detail` masks any field whose key contains key/secret/token/password as `***`; detail capped at 2000 chars; audit writes never block business flow

## [v2.3.0] - 2026-11-02

### Added
- **B1 Test baseline** (project had zero tests): 6 test classes / 48 cases — `ToolRiskTest`, `SandboxPolicyTest`, `SandboxExpressionGuardTest`, `CalculatorToolTest`, `RateLimitServiceTest`, `TraceIdFilterTest`, mirrored package structure
- **B2 LLM evaluation loop**: `EvalSuiteTest` with `@TestFactory` dynamic tests, exact/prefix assertions, `[EVAL-FAIL]` details and `[EVAL-SUMMARY]`; `calculator-basic.yaml` with 20 fixed cases; directory guard against "empty run passes"
- **B3 Release governance**: `CHANGELOG.md` (Keep a Changelog + SemVer, backfilled to v1.0.0); Flyway for incremental migrations (`baseline-on-migrate` + `baseline-version=1`, `init.sql` remains the build-from-scratch source of truth)

### Fixed
- Calculator power operator never worked: Nashorn does not support `**`, so `replaceAll("^","**")` was a syntax error — rewritten to `Math.pow(a,b)` with bracket/nested operand scanning and integer float normalization
- Chained power `2^3^2` produced an illegal expression (`Math.powMath.pow(2,3)`) because the left-operand scan dropped the function name prefix
- Integers above int range printed in scientific notation (`999999*999999` → `9.99998000001E11`) — normalized via `BigDecimal.toPlainString`

> The three defects above were found by the new tests and evaluation suite; manual smoke testing had never covered them.

## [v2.2.0] - 2026-11-02

### Added
- **A1 MCP tools restored** (fixes a v2.1.0 regression where `external=sandbox` with only a `calculator` adapter made every plugin/MCP tool fail): switched to **bounded direct execution** — `external` defaults to `direct`, native `HttpMcpTransport.timeout` + `DefaultMcpClient.toolExecutionTimeout` (30s, configurable), result length cap (100k chars, configurable, truncation annotated), full audit logging
- **A2 OpenTelemetry-lite**: `spring-boot-starter-actuator` + `micrometer-registry-prometheus`; `/actuator/health` public for probes, other `/actuator/**` requires ADMIN; `TraceIdFilter` (X-Trace-Id passthrough or generation → MDC → `%X{traceId}` in logs, finally cleanup, response header echo, input sanitization); traceId propagated into sandbox child processes via three-segment protocol
- **A3 Rate limiting**: in-process token bucket (`RateLimitService` + `RateLimitFilter`) on `/api/chat*` and `/api/agent/chat*`; 429 + `Retry-After`; authenticated requests keyed by username, anonymous by IP (X-Forwarded-For first); layered with quota (rate vs daily total)

### Changed
- `external` risk level default changed from `sandbox` to `direct` (MCP execution is pure HTTP/SSE with no local code execution; JVM isolation gives zero security benefit at 500ms+ cost per call)

### Fixed
- Sandbox materialization cache did not invalidate on rebuild (stale worker class reused, causing protocol mismatch) — cache key now includes jar path + size + mtime, plus worker class existence check
- `logging.pattern` was inserted between `level:` and its children, breaking startup (`Failed to bind logging.level`)
- Redis being unreachable pulled overall health to DOWN — Redis is an optional acceleration layer, so it no longer participates in overall health by default (`GEWU_HEALTH_REDIS_ENABLED=false`)

## [v2.1.0] - 2026-11-02

### Added
- **B1 Tool risk classification**: `ToolRisk` (SAFE/DYNAMIC/EXTERNAL/DANGEROUS) + risk registry in ToolRegistry; `SandboxPolicy` (direct/sandbox/disabled); fail-closed rejection in `ToolRegistry.execute`; DANGEROUS unconditional approval via `ToolApprovalGateway`; `/api/settings/tool-risks` management API (GET snapshot / POST elevate, ADMIN)
- **B2 Process-level sandbox**: `SandboxWorker` (isolated child JVM, pure-JDK protocol) + `SandboxRunner` (spawn with `-Xmx`, timeout `destroyForcibly()`, drain threads, startup self-check, adaptive classpath for dev/fat-jar incl. Spring Boot 3.2 nested URL); `ToolRegistry.execute` routes `requireSandbox` → sandbox
- **B3 Expression hardening**: whitelist character validation on both direct and sandbox paths (blocks `Java.type` / identifiers / multi-statement injection), 200-char limit

### Changed
- `dangerous` risk level now unconditionally requires approval (priority over tool-level whitelist and agent policy); approval gateway is `new`-instantiated → explicit `setRiskSource` injection in `AgentService.init()`
- Default policy: `external=sandbox`, `on-unavailable=reject` (fail-closed); yml `gewu.sandbox.policy.*`

## [v2.0.1] - 2026-11-02

### Fixed
- Plugin tool allowlist now actually enforced: `mcp_server.tool_allow` persisted; `McpClientHolder.connectAndBridge` filters by allowlist (5 call sites incl. startup restore); JSON-array or comma-separated formats
- Skill directory configurable: runtime `setSkillsDir` (memory-only, restore on restart), `GET/POST /api/settings/skills/dir`, yml `gewu.skills.dir` with env override, settings panel

## [v2.0.0] - 2026-10-30

### Added
- **R1 Multi-agent orchestration**: master/worker roles (`role`, `allowed_workers`), `agent_dispatch` tool (whitelisted, auditable), child-session execution with result propagation, single-level orchestration tree
- **R2 Public skill library**: `SKILL.md` scanning as prompt packages (read-only, frontmatter parsing), injection into system prompts, `/api/settings/skills` API
- **R3 Plugin registry**: MCP-server-based plugins, `plugin_registry` table, one-click install bridging into `mcp_server`, builtin samples (filesystem/fetch/time/memory), `/api/settings/plugins` API, docs/PLUGIN.md
- Frontend: master badge/role UI, skill picker, plugin registry panel, parent-child session tree

### Fixed
- Child-session persistence (F-1): sync `executeLoop` now persists user/assistant messages, tool trace, token stats
- DTO silent field drop for `role`/`allowedWorkers`

## [v1.1.0] - 2026-10-30

### Added
- **C1 Parent-child sessions**: derivation (clone parent systemPrompt + summary), auto result propagation, single-level tree
- **C2 Checkpoint**: `agent_execution` persistence for approval state, restart restore, expiry scheduler
- **C3 MCP client**: `McpClientHolder`, bridging, CRUD + enable/disable/test APIs, docs/MCP.md
- Frontend: session tree display and derivation entry

## [v1.0.1] - 2026-10-28

### Added
- B1 Session ownership (`user_id` migration, list isolation, operation gates)
- B2 Session management (rename via `remark`, groups with collapse UI)
- B3 Slash commands (`/clear` `/reset` `/compact`) + context compression (`context_summary`, auto-compact)
- B4 Parent-child session groundwork
- B5 Ollama chat compatibility (embedding blocked by fixed vector dimension)

## [v1.0.0] - 2026-10-20

### Added
- 5 user-facing features: model config center, knowledge base + retrieval testbench, prompt templates + wizard, reports (3 views), token quota
- Containerization, docs, release engineering, org public repo
