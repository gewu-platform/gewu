# 角色权限矩阵（多租户企业化 RBAC 分层，V3.0.0 enterprise）

> 来源：用户 2026-12-30 指定「企业化版本要对不同菜单模块的角色归属做好划分」。
> 机制：URL 层粗粒度放行（SecurityConfig `hasAnyRole`）→ 方法层权限点细粒度判定（`@PreAuthorize` hasAuthority，V24 注册表 + V115 分层授予）→ 数据层租户拦截（MyBatis TenantLine 白名单九表 + 审计/授权/计费显式租户校验）。

## 角色

| 角色 | code | 语义 |
|---|---|---|
| 平台管理员 | `ROLE_ADMIN`（名单制 + DB） | 全平台：租户生命周期、平台设置、跨租户审计、平台计费 |
| 租户管理员 | `ROLE_TENANT_ADMIN` | **本租户**管理面：成员日常管理、Agent/工作流/调度/知识库运营、授权审批、本租户计费与审计 |
| 普通成员 | `ROLE_USER` | 对话/知识库使用/个人配置；受限 Agent 需申请授权（R9） |

## 菜单模块 × 角色矩阵

| 菜单/模块 | 菜单入口角色 | 管理能力 | 权限点 | 平台 ADMIN | 租户 TENANT_ADMIN | 成员 USER |
|---|---|---|---|---|---|---|
| 对话（/chat） | 全员 | 个人会话/附件/steering | — | ✓ | ✓ | ✓ |
| 知识库（/knowledge） | 全员 | 库级 ACL（R3.6：创建人可见+显式共享） | `knowledge:ops`（重建索引/重嵌入） | ✓ | ✓（本租户） | 使用（库级 ACL 约束） |
| Prompt 模板（/prompt） | 全员 | 个人/公共模板 | — | ✓ | ✓ | ✓ |
| 监控（/monitor） | 全员（分区收敛） | ADMIN 报表仅平台管理员可见 | — | ✓ 全量 | ✓ 基础 | ✓ 基础 |
| Agent（/agent） | `agent:definitions:manage` | 定义管理/工具审批 | `agent:definitions:manage` / `agent:approval:manage` | ✓ | ✓（本租户） | ✗（受限 Agent 走申请授权） |
| 设置（/settings） | 全员可见，分区按权限点收敛 | 见下分区表 | 各分区权限点 | — | — | — |
| 模型管理（/models） | 全员 | 模型切换/连通性测试 | `tenant:model:manage`（供应商/目录/定价编辑） | ✓ | ✓（本租户） | 使用（选择已配模型） |

### 设置页分区 × 角色

| 分区 | 权限点 | ADMIN | TENANT_ADMIN | USER |
|---|---|---|---|---|
| 账户/对话/数据/记忆/公共 Skill/插件仓库 | `settings:manage`（Skill/插件/工具分级/MCP/系统模型） | ✓ | ✗（平台级） | ✗ |
| 审计日志 | `settings:manage`（跨租户） / `tenant:audit:view`（强制本租户） | ✓ | ✓（本租户） | ✗ |
| 模型设置（chat 模型配置） | `tenant:model:manage` | ✓ | ✓（本租户） | ✗ |
| 企业化管理（租户面板） | `settings:manage` | ✓ | ✗（平台级） | ✗ |
| 企业化管理（计费视图/工具配额） | `tenant:billing:manage` / `settings:manage` | ✓ | ✓（本租户） | ✗ |
| Agent 授权管理 | `agent:grants:manage` / `settings:manage` | ✓ | ✓（本租户授权行） | ✗ |

## 端点级授权语义（V115 后）

| 端点组 | 权限 | 租户约束 |
|---|---|---|
| `/api/billing/balance` | 认证 | 固定本租户 |
| `/api/billing/recharge` | `settings:manage`（平台动作） | 任意租户 |
| `/api/billing/records`、`/stats/*`、`/pricing-alerts` | `settings:manage` ∨ `tenant:billing:manage` | 本租户 |
| `/api/billing/tenants`（列表/建/启停） | `settings:manage`（平台） | — |
| `/api/billing/tool-quotas` | `settings:manage` | —（平台维护，本版不放开） |
| `/api/agent/grants/pending`、`/agent/{id}`、`/{id}/approve\|reject\|revoke` | `settings:manage` ∨ `agent:grants:manage` | 服务层 `assertManageable`：租户管理员仅本租户授权行 |
| `/api/agent/grants/state/{id}`、`/request/{id}` | 认证（成员自助） | — |
| `/api/settings/audit-logs` | `settings:manage` ∨ `tenant:audit:view` | 非平台管理员强制 `tenantId=本租户`（传入参数被覆盖） |
| `/api/settings/llm-*`（供应商/模型/目录） | `settings:manage` ∨ `tenant:model:manage` | `llm_provider` 租户行拦截隔离 |
| `/api/agent/definitions/**`、`/api/workflow/definitions/**`、`/api/schedules/**` | 对应 `*:manage` 权限点 | 租户行拦截隔离 |
| `/api/trace/**`、`/actuator/**`、`/api/evals/**` | `settings:manage` / `trace:view` / `evals:manage`（平台） | — |
| 成员侧自助 | `/api/billing/*`（余额）、`/api/agent/grants/state|request`、个人中心 | — |

## 分层防线

1. **URL 层**（SecurityConfig）：`/api/settings/**`、`/api/schedules/**`、`/api/agent/definitions/**`、`/api/workflow/definitions/**`、`/api/knowledge/*运营*`、`/api/agent/approval/*` 放行 `ADMIN ∨ TENANT_ADMIN`（粗粒度）；`/api/trace|evals|actuator` 保持 ADMIN。
2. **方法层**（@PreAuthorize 权限点，V24 注册表 + V115 授予）：动词级判定；`PermissionRegistrySelfCheck` 启动自检防拼写漂移。
3. **数据层**：九表白名单租户拦截（R2/R3）+ 显式租户校验（审计强制覆盖、授权行 `assertManageable`、计费按 TenantContext）。

## 已知取舍

- 成员管理（租户内用户列表/停用/重置密码）尚未建端点——首版 TENANT_ADMIN 成员管理由平台管理员代办；候选下一版补 `tenant:members:manage`。
- `tenant:tool-quotas` 维护保持平台级（租户管理员可看自身配额视图属候选）。
- `trace:view` / `evals:manage` 未授予租户管理员（回放/评测含跨租户语义，收紧处理）。
