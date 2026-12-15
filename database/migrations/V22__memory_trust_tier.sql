-- V22: 记忆信任分层（feat-03/M-8 两档方案，防持久记忆投毒）
-- 背景：auto 沉淀（会话结束 LLM 抽取记忆）启用后，LLM 可被一句对话诱导改写/删除既有记忆——
--       影响后续所有会话。防线：两档信任——manual（用户亲手写）= 高信任受保护；
--       auto（LLM 沉淀，未来启用）= 普通信任可被后续沉淀演化。
-- 契约（对 auto 写入路径生效，实现时必须遵守）：
--   1. auto 流程仅可新增条目（source='auto'），禁止改写/删除 protected=1 的条目；
--   2. 用户经 UI 手动修改/删除自己的条目不受此限（保护的是「机器改写用户记忆」，不是「用户改记忆」）；
--   3. 注入上下文时带来源标注（[手动]/[自动沉淀·日期]），让用户可察觉可疑记忆。
-- 完整三档 origin class 独立列 + 信任权重降权：挂触发条件（auto 沉淀上线且出现真实投毒事件，
--   或外部工具写入路径出现，见 ROADMAP 决策记录）。

ALTER TABLE memory_entry ADD COLUMN IF NOT EXISTS protected INT NOT NULL DEFAULT 0;
COMMENT ON COLUMN memory_entry.protected IS '防投毒保护位（feat-03/M-8 两档信任）：1=manual 用户手写，auto 沉淀流程禁止改写/删除；0=auto 可演化';
UPDATE memory_entry SET protected = 1 WHERE source = 'manual';
