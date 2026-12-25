-- V2.23.0 MA1：记忆管线 origin 闭集 + episodic 收集层（对标 OpenClaw memory-core provenance 架构）
-- 背景：V22 两档信任（protected/source=manual|auto）解决「机器改写用户记忆」；本迁移补齐
--       「来源分类闭集 + 候选暂存层」，为后台 consolidation（MA4）与 session-kind 门控（MA3）供数据面。
-- 依据：docs/plan/V2.23.0-PLAN.md MA 组；OpenClaw memory-architecture（origin: owner/agent/untrusted/system
--       四类闭集 + session-kind 门控 + supersession key）。
-- 契约（与 V22 契约叠加，实现时必须遵守）：
--   1. origin 分类保守：来源不明按 'untrusted' 处理，绝不默认 'agent'；
--   2. manual → origin='manual' 且 protected=1 映射保留（V22 语义不变）；
--   3. cron/子Agent 会话产物 origin 结构性不得为 'manual'（MA3 门控在服务层执行）；
--   4. 注入上下文时带来源标注（[手动]/[自动沉淀·日期]/[外部·待验证]）。

-- 1) memory_entry 补 origin 闭集列与 supersession key
ALTER TABLE memory_entry ADD COLUMN IF NOT EXISTS origin VARCHAR(20) NOT NULL DEFAULT 'manual';
ALTER TABLE memory_entry ADD COLUMN IF NOT EXISTS supersession_key VARCHAR(128) DEFAULT NULL;
COMMENT ON COLUMN memory_entry.origin IS '来源闭集（V2.23.0 MA1）- manual 用户亲手写 | agent 模型自用户内容推导 | untrusted 外部内容推导（工具输出/非本人消息）| system 运行时指令（结构性禁止沉淀）';
COMMENT ON COLUMN memory_entry.supersession_key IS '替代锚（V2.23.0 MA5）：主题归一化键，新观察替代旧事实而非堆积；NULL=不参与替代';

-- 存量回填：source → origin 映射（manual→manual，auto→agent；V22 遗留行无第三态）
UPDATE memory_entry SET origin = 'manual' WHERE source = 'manual';
UPDATE memory_entry SET origin = 'agent'  WHERE source = 'auto';

-- 检索索引：consolidation 合并扫描按 user+origin 过滤
CREATE INDEX IF NOT EXISTS idx_memory_entry_user_origin ON memory_entry(user_id, origin);

-- 2) episodic 候选暂存层（MA2：写路径与回复路径分离的收集表）
--    候选来源：会话收尾钩子（interactive）与压缩前 flush（CP2）；cron/子Agent 会话不产候选（MA3 在服务层拦截）。
CREATE TABLE IF NOT EXISTS memory_candidate (
    id               BIGSERIAL      PRIMARY KEY,
    user_id          BIGINT         NOT NULL,
    agent_id         VARCHAR(128)   DEFAULT NULL,
    session_id       VARCHAR(64)    DEFAULT NULL,          -- 源会话（供 forget 反向剔除，对齐 OpenClaw provenance deletion）
    session_kind     VARCHAR(20)    NOT NULL DEFAULT 'interactive',  -- interactive|cron|subagent（门控依据，入库时即定型）
    origin           VARCHAR(20)    NOT NULL DEFAULT 'agent',        -- 候选推导来源（同 memory_entry.origin 闭集）
    content          TEXT           NOT NULL,
    category         VARCHAR(20)    NOT NULL DEFAULT 'fact',         -- fact|preference|decision（沿用主表口径）
    supersession_key VARCHAR(128)   DEFAULT NULL,
    status           VARCHAR(20)    NOT NULL DEFAULT 'pending',      -- pending|promoted|rejected（consolidation 终态）
    promote_entry_id BIGINT         DEFAULT NULL,                    -- 晋级后指向 memory_entry.id
    create_time      TIMESTAMP      DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE memory_candidate IS '记忆候选暂存（V2.23.0 MA2）：episodic 收集层，后台 consolidation 唯一消费方；session-kind 门控在写入端即拦截 cron/subagent';
CREATE INDEX IF NOT EXISTS idx_memory_candidate_pending ON memory_candidate(user_id, status);

-- init.sql 双轨同步（同 V2.22.0 R-A 惯例：迁移与 init 双写）
