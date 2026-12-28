# llm_model 拆表设计稿（V3.0.0 R1 计量计费前置设计）

> 2026-12-28 · 目的：enterprise 拉出前定稿，避免 enterprise 分支上做破坏性迁移。
> 背景：V2.24.0 在 `llm_provider` 上加 capabilities/fallback_names（一行一模型的扁平结构，与 openclaw `models.providers.*.models[]` 同构）。R1 计量计费需要**模型维度定价**，而 PLAN 复核已注明「模型标识不稳定：agent config 的 modelId 常为供应商端点 ID（ep-xxx），同一端点可换模型」。

## 一、为什么现在不拆、什么时候拆

**不拆的理由（V2.24.0 决策）**：当前单供应商单模型为主，扁平结构够用；拆表是纯结构重构，无用户价值增量。
**拆的时机**：enterprise 分支 R1（计量计费）开工首件事——定价表 `model_pricing` 需要 model 维度主键，扁平结构上做定价会出现「端点 ID 换模型 → 定价错配」。

## 二、目标模型

```
llm_provider（供应商凭据）           —— 瘦身：只留连接信息
  id, name(唯一), provider_type(chat/embedding/rerank),
  vendor, base_url, api_key_enc, api_keys(jsonb R5 预留), is_active, description

llm_model（模型条目，1:N）           —— 从 provider 迁出
  id, provider_id(FK), model_ref(供应商侧 id：ep-xxx 或 glm-5.3-flash),
  display_name, alias(唯一,可空),
  mode(chat/embedding/rerank), capabilities(jsonb),
  context_window, max_output, params_b,
  pricing: jsonb {input, output, cached_input} 元/1M tokens —— R1 直接消费
  status(active/deprecated/disabled),
  source(manual/catalog/api_discover/scan),
  health: jsonb {last_ok_at, last_fail_at, consecutive_fails},
  fallback_model_id(FK->llm_model.id, nullable) —— 链从 jsonb 改 FK 链式（或保持 jsonb 数组，见 §四 取舍）

model_pricing（定价历史，R1 新表）
  id, model_id(FK), effective_from, input_price, output_price, cached_input_price
  —— 调价历史保留（企业计费审计要求）；llm_model.pricing 是当前生效快照

兼容视图 v_llm_provider_model（UNION 视图：name/model_name/capabilities 老字段）
  —— 迁移过渡期消费方零改动；enterprise 内逐模块切换到新表后删视图
```

## 三、迁移策略（enterprise 分支 V101+）

1. **V101**：建 `llm_model` + `model_pricing`；从 `llm_provider` 每行拆 1 条 model（model_name→model_ref，capabilities/fallback 随迁）
2. **V102**：建兼容视图 `v_llm_provider_model`；`knowledge_library.embedding_provider_id` FK 改指 provider（不变），embedding 绑定读视图
3. **消费方切换（enterprise 分支内逐步）**：ModelProviderService.toChatModelConfig 改 join llm_model；vision 校验 resolveCapabilities 改 model 维度；计量按 model_ref 归属
4. **V103+**：消费方全部切换后删 llm_provider 上 model_name/capabilities/fallback_names 列

## 四、关键取舍

| 决策点 | 选择 | 理由 |
|---|---|---|
| fallback 链形态 | **保持 jsonb 数组**（存 model_id 列表），不搞 FK 链式 | 链式 FK 使"重排/插入"需要多行更新；jsonb 数组一次性读写，校验在 Service 层（已有）；openclaw 同为有序数组 |
| 定价放 llm_model.pricing 还是独立表 | **两者**：pricing 快照列 + model_pricing 历史表 | 快照读性能（对话热路径），历史表满足审计；R1 T1.3 后扣按快照，对账按历史 |
| 端点 ID 换模型 | model_ref 保留精确 ID + **catalog 前缀匹配族**（V2.24.0 已有）作为定价兜底 | PLAN 复核补充的原话："定价表需支持精确端点 ID + 模型名前缀"——V2.24.0 catalog 匹配机制直接复用 |
| capability/fallback 是否留在 provider | 迁到 model | 多模型供应商（newapi 网关 40+ 模型）能力各不相同；provider 级声明在多模型下语义崩塌 |

## 五、工作量预估（enterprise R1 内）

- V101/V102 迁移 + 兼容视图：1 天
- ModelProviderService/LlmProviderService 消费方切换：1.5 天
- 计量计费接线（R1 T1.1~T1.4 主体）：随 R1 原计划
- 风险：knowledge_library FK 语义变化（embedding_provider_id 指 provider 不变，低险）
