-- V2.22.0 R-A（前置 A）：工作流定义迁库——`WorkflowDefinitionRegistry` 从「本地文件 + 60s 快照」
-- 改为「DB 表 + 缓存失效」，TRUST-MODEL 扩容禁区组件清一半；V3.0.0 R3（定义挂租户）/R3.5（版本快照回滚）的硬前置。
-- 取舍记录：本版仅 version 列预留，不做版本快照/回滚（R3.5 属企业化）；不做可视化编辑器（另立项）。
-- 存量导入：database/workflows/*.json 四个 demo 定义随迁移逐文件导入，导入后文件保留为只读种子（重建环境用），
-- 不再作为运行时真相源；registry 运行时只读 DB。

CREATE TABLE IF NOT EXISTS workflow_definition (
    id            VARCHAR(128)    PRIMARY KEY,
    name          VARCHAR(256)    NOT NULL,
    graph_json    TEXT            NOT NULL,
    enabled       INT             NOT NULL DEFAULT 1,
    version       INT             NOT NULL DEFAULT 1,
    creator_id    VARCHAR(64)     DEFAULT NULL,
    create_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP,
    update_time   TIMESTAMP       DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE workflow_definition IS '工作流定义表（V2.22.0 R-A）：定义迁库，graph_json 为 WorkflowGraph JSON';
COMMENT ON COLUMN workflow_definition.id IS '定义 ID（原文件名去扩展名；JSON 内 id 需一致，保存时校验）';
COMMENT ON COLUMN workflow_definition.name IS '定义名称（冗余自 JSON.name，列表展示用）';
COMMENT ON COLUMN workflow_definition.graph_json IS '完整 WorkflowGraph JSON（nodes/edges 结构校验在服务层执行）';
COMMENT ON COLUMN workflow_definition.enabled IS '是否启用 - 1=启用 0=禁用（禁用后 registry 不加载，运行/调度受理失败）';
COMMENT ON COLUMN workflow_definition.version IS '定义版本号（保存即 +1；R3.5 企业化版本快照的前置列，本版不实现快照）';
COMMENT ON COLUMN workflow_definition.creator_id IS '创建人（用户名；迁移导入行为 system）';

-- 存量导入（幂等：ON CONFLICT DO NOTHING；导入者记 system；JSON 与 database/workflows/*.json 逐字一致）
INSERT INTO workflow_definition (id, name, graph_json, enabled, version, creator_id)
VALUES ('demo-linear', '线性直答（start → llm → end）',
'{
  "id": "demo-linear",
  "name": "线性直答（start → llm → end）",
  "nodes": [
    { "id": "start", "type": "start" },
    { "id": "answer", "type": "llm", "outputKey": "answer",
      "config": { "prompt": "请用一句话回答：{{query}}" } },
    { "id": "end", "type": "end" }
  ],
  "edges": [
    { "source": "start", "target": "answer" },
    { "source": "answer", "target": "end" }
  ]
}', 1, 1, 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO workflow_definition (id, name, graph_json, enabled, version, creator_id)
VALUES ('demo-branch', '条件分支示例（按意图路由：知识问答 or 直答）',
'{
  "id": "demo-branch",
  "name": "条件分支示例（按意图路由：知识问答 or 直答）",
  "nodes": [
    { "id": "start", "type": "start" },
    { "id": "retrieve", "type": "knowledgeRetrieval", "outputKey": "knowledge",
      "config": { "query": "{{query}}", "topK": 3 } },
    { "id": "ragAnswer", "type": "llm", "outputKey": "answer",
      "config": { "prompt": "基于以下资料回答：\n{{knowledge.summary}}\n问题：{{query}}" } },
    { "id": "directAnswer", "type": "llm", "outputKey": "answer",
      "config": { "prompt": "请直接回答：{{query}}" } },
    { "id": "end", "type": "end" }
  ],
  "edges": [
    { "source": "start", "target": "retrieve" },
    { "source": "retrieve", "target": "ragAnswer", "condition": "{{knowledge.hitCount}} != ''0''" },
    { "source": "retrieve", "target": "directAnswer", "condition": "{{knowledge.hitCount}} == ''0''" },
    { "source": "ragAnswer", "target": "end" },
    { "source": "directAnswer", "target": "end" }
  ]
}', 1, 1, 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO workflow_definition (id, name, graph_json, enabled, version, creator_id)
VALUES ('demo-rag-answer', '检索增强问答（start → knowledgeRetrieval → llm → end）',
'{
  "id": "demo-rag-answer",
  "name": "检索增强问答（start → knowledgeRetrieval → llm → end）",
  "nodes": [
    { "id": "start", "type": "start" },
    { "id": "retrieve", "type": "knowledgeRetrieval", "outputKey": "knowledge",
      "config": { "query": "{{query}}", "topK": 3 } },
    { "id": "answer", "type": "llm", "outputKey": "answer",
      "config": {
        "prompt": "基于以下资料回答问题，资料不足时如实说明。\n资料：\n{{knowledge.summary}}\n\n问题：{{query}}",
        "systemPrompt": "你是格物平台的严谨问答助手。"
      } },
    { "id": "end", "type": "end" }
  ],
  "edges": [
    { "source": "start", "target": "retrieve" },
    { "source": "retrieve", "target": "answer" },
    { "source": "answer", "target": "end" }
  ]
}', 1, 1, 'system')
ON CONFLICT (id) DO NOTHING;

INSERT INTO workflow_definition (id, name, graph_json, enabled, version, creator_id)
VALUES ('demo-tool', '工具节点示例（计算器 + LLM 摘要）',
'{
  "id": "demo-tool",
  "name": "工具节点示例（计算器 + LLM 摘要）",
  "nodes": [
    { "id": "start", "type": "start" },
    { "id": "calc", "type": "tool", "outputKey": "calcResult",
      "config": { "toolName": "calculator",
                  "args": { "arg0": "{{query}}" } } },
    { "id": "summarize", "type": "llm", "outputKey": "answer",
      "config": { "prompt": "计算结果如下：{{calcResult}}\n\n请用一句话向用户解释这个结果。原始问题：{{query}}" } },
    { "id": "end", "type": "end" }
  ],
  "edges": [
    { "source": "start", "target": "calc" },
    { "source": "calc", "target": "summarize" },
    { "source": "summarize", "target": "end" }
  ]
}', 1, 1, 'system')
ON CONFLICT (id) DO NOTHING;
