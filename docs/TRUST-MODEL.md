# 信任边界与单实例语义声明（Trust Model）

> 版本：V2.17.4（arch-02，2026-12-14）· 状态：生效
> 来源：竞品对标审计 arch-02（RuoYi-AI 对标产出）+ AI/LLM 攻击面清单（`ai/gewu/security/ai-llm-attack-classes.md`）
> 定位：声明「哪些隔离是安全边界、哪些组件不支持水平扩容」。新增组件/端点时对照本文件更新。

## 一、信任边界

### 1.1 输入信任分级

| 输入 | 信任级 | 防线 |
|---|---|---|
| HTTP 请求体（消息/参数） | **不可信** | 参数校验（@Valid）；归属校验 `ensureAccessible`（sec-01/08）；配额闸门 |
| `X-Forwarded-For` 头 | **不可信（默认）** | `ClientIpResolver`：`gewu.security.trust-forwarded-for=false` 取 remoteAddr；可信反代显式开启 |
| JWT（Authorization 头） | **不可信** | 签名校验 + typ 双向（sec-04）+ DB 行有效（登出/改密联动）+ 过期判定 |
| LLM 输出（markdown/HTML） | **不可信** | 前端 DOMPurify 净化渲染（sec-02）；引证越界剥离（V2.16.0） |
| 检索文档内容（RAG 证据） | **不可信** | 引证防线三件套；证据与指令分离（delimiter sanitize） |
| 用户上传文件 | **不可信** | 类型白名单 + 10MB 上限 + 解析资源上限（V2.17.2/A2：页数/字符/流硬限） |
| DB 行 / Flyway 迁移 | **可信**（写入经服务层校验后） | 迁移幂等；init.sql 双轨 |
| 环境变量密钥 | **机密** | `GEWU_ENCRYPT_KEY` prod fail-fast（sec-03）；`JWT_SECRET` 外部注入；只进不出（掩码回显） |
| MCP 工具参数 | **不可信**（模型生成） | 沙箱风险分级（dangerous 强制 sandbox）+ 外部风险直执行 + 审计留档（V2.2.0 A1） |

### 1.2 密钥边界

- `GEWU_ENCRYPT_KEY`（AES，llm_provider 密钥加密）：compose `:?` 强制注入，缺失启动失败；接口仅回 `sk-****` 掩码
- `JWT_SECRET`：外部注入（默认值仅存量部署兜底）；泄露 = 全员令牌可伪造，轮换需全端重新登录
- MinIO/PG/Redis 凭据：`.env` 管理，不入仓
- MCP server 认证信息：沙箱适配器 stdin 单次传递，不落盘不进日志（V2.2.0 A1.3）

### 1.3 已知不在边界内的（明示，防止误依赖）

- **前端直连 MinIO 预签名 URL**：历史消息图片读取时动态签名（V2.17.2/A4），7 天有效期由签名决定——签名 URL 本身是访问凭证，勿写入日志/第三方
- **AdminAccounts 名单**（`admin` 硬编码）：V18 RBAC 双轨第一步已落地，显式 DB 授予可叠加；完全名单退役待 arch-01 第二步
- **模型输出侧指令注入**（RAG 间接注入、工具参数操纵）：已有 delimiter 净化与沙箱分级；**审批后参数绑定校验**（V2.17.5/F2：快照比对 + fail-closed）落地「动作确认绑定」防线；语义层防线无穷尽——新增工具/数据源时对照攻击面清单逐项过（见 ai/gewu/security）

## 二、单实例语义声明（水平扩容禁区）

**当前部署形态为单实例。以下组件在多实例下行为错误或退化——扩容前必须逐项改造。**

| 组件 | 当前语义 | 多实例后果 | 升级路径（仅确需扩容时） |
|---|---|---|---|
| `RateLimitFilter` | 进程内令牌桶 | N 实例阈值 ×N，登录爆破面放大 | Redis 分布式限流（Redisson） |
| `AgentApprovalWaiter` | 进程内 ConcurrentHashMap | 决策发到 B 实例，A 实例等待方永远收不到 | Redis Pub/Sub 决策广播 |
| SSE emitter（chat/agent/workflow） | 本地连接表 | 跨实例事件不可达 | Redis Pub/Sub SSE 广播 |
| `WorkflowDefinitionRegistry` | ~~本地文件扫描 + 60s 快照~~ **已迁库（V2.22.0 R-A）：DB 表 workflow_definition 真相源 + 写路径 reload() 缓存失效** | ~~实例间定义版本漂移~~ 已解除（DB 单一真相源） | 已完成（无需进一步改造） |
| `ScheduleService` tick | 本地轮询 + 幂等键缓解 | 双跳触发（幂等兜底但不优雅） | 分布式调度锁（ShedLock/Redisson） |
| `StreamProgressService` | 进程内 Map | A 实例在途生成，B 实例查询不到 | Redis 状态键 |
| `KnowledgeIndexRecovery` / `TaskRuntimeRecovery` | 进程内 @Scheduled + 表状态机 | 多实例同时恢复（幂等，无害但日志噪音） | 调度锁 |
| `ModelFailoverService`（V2.24.0） | 进程内 429 冷却表 + auto fallback 状态机 | 各实例冷却状态独立（同一模型故障时各实例各自探测，行为一致但有额外探测流量）；fallback 公告仅本实例会话可见 | Redis 冷却键（R6 落地时随分布式限流一并收敛） |
| `ModelProviderService` 实例缓存 | 进程内（版本号失效） | 各实例独立缓存（行为一致但密钥重建各自发生，可接受） | 无需改造 |
| `UsageQuotaService` Redis 计数 | **已跨实例安全**（Redis 当日计数） | — | — |

> 审计结论（照抄警示）：RuoYi 的 Redisson 全家桶 / FastGPT 的 BullMQ+Mongo 租约在单实例定位下属过度设计，不引入。中期升级顺序：SSE 广播 → 分布式限流 → 调度锁。

## 三、与竞品差异化的既有防线（不要误砍）

挂起式审批网关、每日 token 配额、Prompt 版本回滚、密钥加密、任务幂等/恢复、评测集——三个对标竞品均无完整对等物。

## 维护约定

1. 新增端点：对照 1.1 表确认输入信任级与防线；新取 IP 处必须走 `ClientIpResolver`
2. 新增进程内状态组件：登记进第二节表格（组件/语义/多实例后果）
3. 新增 Agent 能力/工具/MCP 接入：对照攻击面清单逐项过，结论写 `docs/decisions/`
4. 平台能力评估时以 `docs/ai-agent-platform-industry-standard.md`（行业标准与成熟度分级 L1~L5）为基准；行业标准部分（第一部分）变更需单独说明理由，格物对照部分（第二部分）随版本更新
