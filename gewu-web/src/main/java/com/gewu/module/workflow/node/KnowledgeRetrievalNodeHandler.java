package com.gewu.module.workflow.node;

import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.workflow.engine.WorkflowContext;
import com.gewu.module.workflow.engine.WorkflowNodeDef;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * knowledgeRetrieval 节点：复用 KnowledgeBaseService.search()
 * （V2.9.0 R1 后内部即混合召回 + 可选精排，本节点不重复实现检索逻辑）。
 *
 * <p>config：query（模板，必填）/ topK（默认 3）。
 * 输出 Map：hits（结构化结果列表，供留档）+ summary（拼接文本，供下游 llm 节点模板引用）。</p>
 */
@Component
@RequiredArgsConstructor
public class KnowledgeRetrievalNodeHandler implements WorkflowNodeHandler {

    private final KnowledgeBaseService knowledgeBaseService;

    @Override
    public String type() {
        return "knowledgeRetrieval";
    }

    @Override
    public Object execute(WorkflowNodeDef node, WorkflowContext ctx) {
        String query = ctx.render(node.cfgString("query"));
        int topK = node.cfgInt("topK", 3);

        List<KnowledgeSearchResult> hits = knowledgeBaseService.search(query, topK);
        String summary = hits.stream()
                .map(KnowledgeSearchResult::getContent)
                .filter(c -> c != null && !c.isBlank())
                .collect(Collectors.joining("\n---\n"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hits", hits);
        out.put("summary", summary);
        out.put("hitCount", hits.size());
        return out;
    }
}
