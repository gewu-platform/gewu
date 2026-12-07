package com.gewu.module.agent.support;

import com.gewu.module.agent.definition.AgentConfig;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * V2.11.0 R5/T5.1+T5.2：知识检索 scope 解析（请求参数 &gt; Agent 定义 &gt; 默认）。
 *
 * <p>优先级链：</p>
 * <ol>
 *   <li>请求显式传了 {@code knowledgeDocumentIds} / {@code knowledgeBaseIds} → 用请求绑定；</li>
 *   <li>否则 Agent 定义配置了文档/库绑定 → 回落定义绑定；</li>
 *   <li>两者皆无 → 不注入（沿用 V2.9.1 P8b 旧行为；「全库」需显式绑定 default 库）。</li>
 * </ol>
 *
 * <p>库级 ID 在检索时实时聚合为文档 ID（新增文档自动纳入），与文档级 ID 合并去重；
 * 定义绑定绝不覆盖用户显式意图。</p>
 */
@Component
@RequiredArgsConstructor
public class AgentKnowledgeScopeResolver {

    private final KnowledgeBaseService knowledgeBaseService;

    @Data
    public static class KnowledgeScope {
        /** 本次实际参与检索的文档 ID（保序去重） */
        private List<Long> documentIds = new ArrayList<>();
        /** 本次命中的库级绑定（trace 透出用） */
        private List<String> knowledgeBaseIds = new ArrayList<>();
        /** 绑定来源：request / agent / default */
        private String source = "default";
    }

    public KnowledgeScope resolve(List<Long> requestDocumentIds, List<String> requestBaseIds,
                                  AgentConfig config) {
        KnowledgeScope scope = new KnowledgeScope();
        boolean requestHasBinding = has(requestDocumentIds) || has(requestBaseIds);
        if (requestHasBinding) {
            scope.setSource("request");
            scope.setKnowledgeBaseIds(requestBaseIds == null ? List.of() : requestBaseIds);
            scope.setDocumentIds(merge(requestDocumentIds, requestBaseIds));
            return scope;
        }
        if (config != null && (has(config.getKnowledgeDocumentIds()) || has(config.getKnowledgeBaseIds()))) {
            scope.setSource("agent");
            scope.setKnowledgeBaseIds(config.getKnowledgeBaseIds() == null
                    ? List.of() : config.getKnowledgeBaseIds());
            scope.setDocumentIds(merge(config.getKnowledgeDocumentIds(), config.getKnowledgeBaseIds()));
            return scope;
        }
        // 默认：无绑定 → 不注入（V2.14.0 起无全库检索语义，与 P8b 注入语义一致）
        return scope;
    }

    private List<Long> merge(List<Long> documentIds, List<String> baseIds) {
        LinkedHashSet<Long> out = new LinkedHashSet<>();
        if (documentIds != null) {
            out.addAll(documentIds);
        }
        if (has(baseIds)) {
            out.addAll(knowledgeBaseService.resolveLibraryDocumentIds(baseIds));
        }
        return new ArrayList<>(out);
    }

    private static boolean has(List<?> list) {
        return list != null && !list.isEmpty();
    }
}
