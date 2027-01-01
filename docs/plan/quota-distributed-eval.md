# 配额/限流分布式化评估（V3.0.1 B4.3 · 评估报告，不动代码）

> 依据：V3.0.1-PLAN B4.3「配额/限流上移评估（不动手）」。
> 结论先行：**当前单实例部署下无需改造**；当出现「多实例真实部署」触发条件时，
> 按 §3 方案分两批改造（先限流、后配额），预估 3~4 人日 + 每请求 2 次 Redis 往返的成本。
> 评估日期：2027-01-02。

## 1. 现状盘点（进程内实现的两处）

| 改造点 | 实现位置 | 语义 | 现状约束 |
|---|---|---|---|
| 接口速率限流 | `infrastructure/ratelimit/RateLimitService`（`RateLimitFilter` 调用） | 令牌桶：chat 桶 10/0.5每秒、default 桶 60/5每秒，按 key（userId/IP）独立 | 多实例下各实例独立计数，全局阈值退化为 N 倍；`gewu.ratelimit.*` 配置驱动 |
| 租户工具配额 | `module/agent/service/TenantToolQuotaService` | 仅 EXTERNAL/DANGEROUS 两级：并发 + 分钟窗 + 日额，超限返回模型可见拒绝串（含 Retry-After）并审计 `agent.tenant_quota_denied` | 代码内已显式声明「多实例退化为单实例语义」（T5.4 取舍） |

两处均为纯 JVM 内存态（`ConcurrentHashMap` + `AtomicInteger`/synchronized），无持久化，重启即清零——这是当前**可接受**的：限流与配额是防护网而非计费依据（计费走 DB 流水，不受影响）。

## 2. 分布式化改造点与方案

### 2.1 RateLimitService → Redis 令牌桶

- **方案 A（推荐）**：Lua 脚本原子令牌桶（`HMGET tokens/last_refill` → 计算 → `HMSET`，或 `Redisson` 的 `RRateLimiter`）。key 维度不变（`rl:{scope}:{key}`），`Decision` 结构不变，`RateLimitFilter` 只换依赖。
  - 优点：阈值全局精确；改动面 = 1 个类 + 配置；TTL 兜底 key 回收对齐现有 `evictIdle`。
  - 缺点：每请求 1 次 Redis 往返（~0.5ms 内网）；Redis 不可达时的降级策略必须显式定义（建议：**fail-open 回落进程内桶**，保持"限流是防护网不是可用性单点"的既有取舍）。
- **方案 B**：保留进程内桶 + 多实例按实例数均分阈值（`capacity/N`）。零 Redis 依赖，但突发容量随实例数漂移，仅作过渡。

### 2.2 TenantToolQuotaService → Redis 计数

三类计数分别映射：

| 现状（进程内） | Redis 方案 | 原子性 |
|---|---|---|
| 并发占用（tryAcquire/release 配对） | 租约集合：`SADD` + 成员带过期戳，或 String key `TTL=执行超时` + release `DEL`；泄漏由 TTL 兜底（对齐既有看门狗语义） | Lua |
| 分钟窗计数 | `INCR` + 首次 `EXPIRE 60s`（固定窗，与现语义一致） | INCR 原子 |
| 日额计数 | `INCR` + `EXPIRE 至当日 24:00`（按 Asia/Shanghai 滚动日，需与现 `LocalDate` 语义对齐） | INCR 原子 |

- 超限判定需在一次 Lua 调用内完成（并发 + 分钟 + 日三闸），避免多往返竞态；
- `enabled=0` 旁路（unlimited）语义纯查配置缓存，无需上 Redis；
- 审计事件 `agent.tenant_quota_denied` 落库链路不变。

### 2.3 共同工程项

- Redis 客户端已存在（`infrastructure/redis/RedisCacheService`，可选加速层、不可达静默降级）——新代码必须复用同一降级纪律：**Redis 不可达 = 回落进程内实现 + WARN**，不得把限流/配额做成新的强依赖单点；
- 配置项新增：`gewu.ratelimit.distributed:true|false`、`gewu.quota.distributed:true|false`（默认 false，灰度切换）；
- 测试：进程内/分布式两实现共享决策接口（`Decision` 已是不可变 record，直接复用），嵌入式测试可用 Testcontainers 或复用现有 Redis 容器。

## 3. 成本估算

| 项 | 估算 |
|---|---|
| RateLimitService 分布式化（方案 A + 降级 + 单测） | 1.5 人日 |
| TenantToolQuotaService 三闸 Lua + 租约 + 单测 | 2 人日 |
| 配置项 / 文档（DEPLOY、ARCHITECTURE）/ 冒烟用例同步 | 0.5 人日 |
| 运行时成本 | 每受限请求 +1~2 次 Redis 往返（内网 ~1ms）；Redis 内存增量可忽略（key 数 = 活跃用户/租户量级，TTL 自动回收） |
| 风险 | Redis 抖动时降级路径的行为漂移（全局精确 → 实例内近似）；日额滚动时区语义 |

## 4. 触发条件确认（何时启动改造）

满足任一条即启动（对齐 ROADMAP 既有记录）：

1. **多实例真实部署**：生产/交付环境以 ≥2 实例运行（k8s HPA 或 docker compose replicas>1），限流/配额全局精度成为交付验收项；
2. **租户间配额争议**：多租户场景出现"单实例内额度被其他实例流量挤占"的计费/公平性投诉；
3. **成本闸门失效**：日额兜底因多实例分摊而实际放大 N 倍，导致下游模型成本超预算。

当前部署形态（单容器 `gewu-server`）不满足任一条件 → **本轮仅评估，不动代码**。
