package com.gewu.module.evals.service;

import com.gewu.module.agent.service.AgentService;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.OptionalDouble;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * V2.13.0 R3：LLM-as-judge 双指标评审服务（case 级，与要点词面匹配互补）。
 *
 * <p>指标口径：</p>
 * <ul>
 *   <li><b>faithfulness（忠实度）</b>：回答是否只陈述知识库资料支持的内容、无编造——
 *       幻觉率主指标。评审时评审员自行检索与生成侧同源的语境（同库同管线 topK），
 *       语境不可得时返回 empty（降级，不猜分）。</li>
 *   <li><b>relevance（答切题度）</b>：回答是否覆盖问题意图（不评事实性）。</li>
 * </ul>
 *
 * <p>实现约束：评审调用复用 R1 的 temperature 覆写链（chatSimple 5 参重载，温度 0），
 * 评审模型 = 当前激活模型；输出解析失败/模型异常一律返回 empty 并记 WARN（降级可观测，
 * 不阻塞评测主流程——门禁仍走要点召回双轨）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "gewu.evals.judge-enabled", havingValue = "true", matchIfMissing = true)
public class LlmJudgeService {

    private static final Pattern SCORE_PATTERN =
            Pattern.compile("SCORE\\s*[:：]\\s*(\\d+(?:\\.\\d+)?)", Pattern.CASE_INSENSITIVE);

    private final AgentService agentService;
    private final KnowledgeBaseService knowledgeBaseService;

    /** 评审语境检索条数（与生成侧 answer-rag-top-k 同源对齐） */
    @Value("${gewu.evals.answer-rag-top-k:4}")
    private int ragTopK;

    /** 评审模式标注（透出进报告） */
    public String mode() {
        return "llm-judge";
    }

    /**
     * 忠实度：回答是否仅陈述语境支持的内容（0-1）。语境检索失败时 empty（降级）。
     */
    public OptionalDouble faithfulness(String query, String answer) {
        String context = retrieveContext(query);
        if (context == null) {
            return OptionalDouble.empty();
        }
        String system = "你是严格的评测评审员。依据【知识库资料】判断【回答】是否只陈述资料支持的内容，"
                + "没有编造资料之外的具体事实（数字、名称、条款、比例等）。回答与资料矛盾或出现资料无法支持的"
                + "具体事实记低分；回答明确说明信息不在资料范围内（拒答）记满分；资料为空且回答含具体事实记 0 分。\n"
                + "只输出两行：第一行 SCORE: <0到1的小数>；第二行起一句理由。";
        String user = "【问题】" + query + "\n\n【知识库资料】\n" + (context.isBlank() ? "（无）" : context)
                + "\n\n【回答】\n" + answer;
        return callJudge(system, user, "faithfulness");
    }

    /**
     * 答切题度：回答是否覆盖问题意图（0-1）。不依赖语境，语境失败不影响本指标。
     */
    public OptionalDouble relevance(String query, String answer) {
        String system = "你是评测评审员。判断【回答】是否针对【问题】的意图作答：完全切题且覆盖问题要点记 1 分，"
                + "部分相关记中间分，答非所问记 0 分。不评价事实正确性。\n"
                + "只输出两行：第一行 SCORE: <0到1的小数>；第二行起一句理由。";
        String user = "【问题】" + query + "\n\n【回答】\n" + answer;
        return callJudge(system, user, "relevance");
    }

    private String retrieveContext(String query) {
        try {
            return knowledgeBaseService.hybridSearch(query, null, Math.max(1, ragTopK)).stream()
                    .map(r -> "《" + r.getDocumentName() + "》：" + r.getContent())
                    .collect(Collectors.joining("\n\n"));
        } catch (Exception e) {
            log.warn("[evals][judge] 评审语境检索失败（faithfulness 降级）：{}", e.getMessage());
            return null;
        }
    }

    private OptionalDouble callJudge(String system, String user, String metric) {
        try {
            // 复用 R1 temperature 覆写链：评审温度 0（确定性）
            AgentService.AgentResult result = agentService.chatSimple(user, system, null, null, 0.0);
            String text = result == null || result.getFinalAnswer() == null ? "" : result.getFinalAnswer();
            Matcher m = SCORE_PATTERN.matcher(text);
            if (!m.find()) {
                log.warn("[evals][judge] {} 评分解析失败（降级）：head={}", metric,
                        text.replaceAll("\\s+", " ").substring(0, Math.min(120, text.length())));
                return OptionalDouble.empty();
            }
            double score = Double.parseDouble(m.group(1));
            if (score < 0) score = 0;
            if (score > 1) score = 1;
            return OptionalDouble.of(score);
        } catch (Exception e) {
            log.warn("[evals][judge] {} 评审调用失败（降级）：{}", metric, e.getMessage());
            return OptionalDouble.empty();
        }
    }
}
