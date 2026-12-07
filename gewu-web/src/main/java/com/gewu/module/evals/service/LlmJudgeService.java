package com.gewu.module.evals.service;

import com.gewu.module.agent.service.AgentService;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import com.gewu.module.knowledge.service.KnowledgeLibraryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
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

    /**
     * V2.13.0 收尾 #2：judge 独立模型 ID（空=当前激活模型）。置非空时评审与生成解耦，
     * 消除自我偏好偏差（如生成用火山、评审用 NewAPI 另一路）。
     */
    @Value("${gewu.evals.judge-model:}")
    private String judgeModel;

    /**
     * V2.13.0 收尾 #4：低于该分数触发复评（0=关闭）。
     */
    @Value("${gewu.evals.judge-recheck-below:0.8}")
    private double judgeRecheckBelow;

    /** 复评额外次数（取中位数；判定「评审不稳定」的方差阈值） */
    @Value("${gewu.evals.judge-recheck-runs:2}")
    private int judgeRecheckRuns;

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
            // V2.14.0 R4：评审语境与生成侧同源（评测库），topK 对齐 answer-rag-top-k
            return knowledgeBaseService.hybridSearchInLibraries(
                    query, List.of(KnowledgeLibraryService.EVALS_LIBRARY_ID), Math.max(1, ragTopK), null).stream()
                    .map(r -> "《" + r.getDocumentName() + "》：" + r.getContent())
                    .collect(Collectors.joining("\n\n"));
        } catch (Exception e) {
            log.warn("[evals][judge] 评审语境检索失败（faithfulness 降级）：{}", e.getMessage());
            return null;
        }
    }

    /**
     * V2.13.0 收尾 #7：两模型逐 case 择优（A/B/TIE）。与打分式评审不同，
     * pairwise 不受评分尺度漂移影响；随机化展示顺序的防偏设计由调用方保证。
     */
    public OptionalDouble prefer(String query, String answerA, String answerB) {
        String system = "你是评测评审员。给定【问题】与两个模型的回答 A、B，判断哪个更好地回答了问题意图"
                + "（不评事实正确性，只评覆盖与切题）。A 明显更好输出 PREFER: A；B 明显更好输出 PREFER: B；"
                + "相当输出 PREFER: TIE。只输出一行 PREFER: X，随后一句理由。";
        String user = "【问题】" + query + "\n\n【回答 A】\n" + answerA + "\n\n【回答 B】\n" + answerB;
        try {
            AgentService.AgentResult result = agentService.chatSimple(user, system,
                    judgeModel == null || judgeModel.isBlank() ? null : judgeModel, null, 0.0);
            String text = result == null || result.getFinalAnswer() == null ? "" : result.getFinalAnswer();
            Matcher m = Pattern.compile("PREFER\\s*[:：]\\s*(A|B|TIE)", Pattern.CASE_INSENSITIVE).matcher(text);
            if (!m.find()) {
                log.warn("[evals][judge] pairwise 解析失败（降级为 TIE）：head={}",
                        text.replaceAll("\\s+", " ").substring(0, Math.min(120, text.length())));
                return OptionalDouble.of(0); // 0 编码 TIE
            }
            String pick = m.group(1).toUpperCase();
            return OptionalDouble.of("A".equals(pick) ? 1 : "B".equals(pick) ? -1 : 0);
        } catch (Exception e) {
            log.warn("[evals][judge] pairwise 调用失败（降级为 TIE）：{}", e.getMessage());
            return OptionalDouble.of(0);
        }
    }

    private OptionalDouble callJudge(String system, String user, String metric) {
        OptionalDouble first = callJudgeOnce(system, user, metric);
        if (first.isEmpty() || judgeRecheckBelow <= 0 || judgeRecheckRuns <= 0) {
            return first;
        }
        // V2.13.0 收尾 #4：低分复评取中位数——低分可能是一次性误判，
        // 多次评审中位数更稳；分数离散大时记「评审不稳定」告警（可观测）
        if (first.getAsDouble() >= judgeRecheckBelow) {
            return first;
        }
        List<Double> samples = new ArrayList<>();
        samples.add(first.getAsDouble());
        for (int i = 0; i < judgeRecheckRuns; i++) {
            OptionalDouble retry = callJudgeOnce(system, user, metric);
            retry.ifPresent(samples::add);
        }
        java.util.Collections.sort(samples);
        double median = samples.get(samples.size() / 2);
        double min = samples.get(0);
        double max = samples.get(samples.size() - 1);
        if (max - min > 0.3) {
            log.warn("[evals][judge] {} 评审不稳定：samples={}（极差 > 0.3，取中位数 {}）",
                    metric, samples, median);
        } else {
            log.info("[evals][judge] {} 低分复评：samples={} → median={}", metric, samples, median);
        }
        return OptionalDouble.of(median);
    }

    private OptionalDouble callJudgeOnce(String system, String user, String metric) {
        try {
            // 复用 R1 temperature 覆写链：评审温度 0（确定性）；judge-model 非空时走独立模型（#2）
            AgentService.AgentResult result = agentService.chatSimple(user, system,
                    judgeModel == null || judgeModel.isBlank() ? null : judgeModel, null, 0.0);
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
