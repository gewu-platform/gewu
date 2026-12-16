package com.gewu.module.knowledge.service;

import com.gewu.client.LangChain4jConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * V2.18.0/F-1.1：Query 扩展（multiQuery 召回，对标 FastGPT）。
 *
 * <p>用当前激活 chat 模型把原问改写成若干不同角度的检索查询，与原始查询一起参与召回，
 * 结果按 chunkId 合并去重（同 chunk 取最高分）——低成本提升召回覆盖面。
 * 任何失败（模型不可用/超时/解析失败）静默降级为仅原始查询，绝不阻断检索。</p>
 *
 * <p>注意：仅用于对话/Agent 的 RAG 注入链路；评测门禁（RetrievalEvalGateTest）保持
 * 确定性基线语义不接扩展（评测的可复现性红线）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QueryExpansionService {

    private final LangChain4jConfig langChain4jConfig;

    /** 开关（默认开启；关=仅原始查询） */
    @Value("${gewu.rag.query-expansion.enabled:true}")
    boolean enabled;

    /** 最多生成的改写查询数（含原始共 1+N） */
    @Value("${gewu.rag.query-expansion.max-queries:2}")
    int maxQueries;

    /**
     * 扩展查询：返回 [原始查询, 改写1, 改写2...]。失败/关闭时返回单元素列表。
     */
    public List<String> expand(String query) {
        if (!enabled || query == null || query.isBlank()) {
            return query == null ? List.of() : List.of(query);
        }
        try {
            String prompt = "你是检索查询改写助手。请把用户的原始问题改写成 "
                    + Math.max(1, maxQueries) + " 条不同角度的检索查询（与问题同语言），"
                    + "每行一条，不要编号、不要解释：\n" + query;
            var model = langChain4jConfig.getActiveChatModel();
            String reply = model.chat(prompt);
            if (reply == null || reply.isBlank()) {
                return List.of(query);
            }
            Set<String> distinct = new LinkedHashSet<>();
            distinct.add(query.trim());
            for (String line : reply.split("\\r?\\n")) {
                String s = line.trim();
                // 清洗可能的编号/项目符号
                s = s.replaceFirst("^[-*•\\d.、) ]+", "").trim();
                if (!s.isBlank() && s.length() <= 200 && distinct.size() <= maxQueries) {
                    distinct.add(s);
                }
                if (distinct.size() > maxQueries) {
                    break;
                }
            }
            List<String> out = new ArrayList<>(distinct);
            log.info("[F-1.1] Query 扩展：原问='{}' → {} 条查询", query, out.size());
            return out;
        } catch (Exception e) {
            log.warn("[F-1.1] Query 扩展失败（降级为原始查询）：{}", e.getMessage());
            return List.of(query);
        }
    }
}
