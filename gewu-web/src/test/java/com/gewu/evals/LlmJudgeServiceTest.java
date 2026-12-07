package com.gewu.evals;

import com.gewu.module.agent.service.AgentService;
import com.gewu.module.evals.service.LlmJudgeService;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.13.0 R3：LLM-as-judge 单测（Mockito，无真实 LLM）。
 *
 * <p>覆盖：SCORE 解析成功 / 解析失败降级 empty / 越界分数截断 /
 * faithfulness 语境检索失败降级 empty / relevance 不依赖语境 /
 * 评审调用走 temperature 0 覆写（chatSimple 5 参重载）。</p>
 */
@ExtendWith(MockitoExtension.class)
class LlmJudgeServiceTest {

    @Mock
    private AgentService agentService;

    @Mock
    private KnowledgeBaseService knowledgeBaseService;

    private LlmJudgeService judge;

    @BeforeEach
    void setUp() {
        judge = new LlmJudgeService(agentService, knowledgeBaseService);
        ReflectionTestUtils.setField(judge, "ragTopK", 4);
        // 评审语境检索默认成功返回一篇文档（个别用例内覆盖）
        // V2.14.0 R4：judge 语境检索改走 hybridSearchInLibraries（评测库限定）
        lenient().when(knowledgeBaseService.hybridSearchInLibraries(
                        anyString(), any(), anyInt(), any()))
                .thenReturn(List.of(doc("《格物平台架构说明.md》：核心由四层组成。")));
    }

    private KnowledgeSearchResult doc(String content) {
        KnowledgeSearchResult r = new KnowledgeSearchResult();
        r.setDocumentName("格物平台架构说明.md");
        r.setContent(content);
        return r;
    }

    private void script(String reply) {
        AgentService.AgentResult result = new AgentService.AgentResult();
        result.setFinalAnswer(reply);
        when(agentService.chatSimple(anyString(), anyString(), eq(null), eq(null), eq(0.0)))
                .thenReturn(result);
    }

    @Test
    void faithfulness_解析成功() {
        script("SCORE: 0.80\n理由：回答与资料一致。");
        OptionalDouble v = judge.faithfulness("格物平台由几层组成？", "核心由四层组成。");
        assertThat(v.isPresent()).isTrue();
        assertThat(v.getAsDouble()).isEqualTo(0.80);
    }

    @Test
    void relevance_解析成功且不依赖语境() {
        // 语境检索失败也不影响 relevance（重打桩用 lenient：部分用例不会触达该 stub）
        lenient().when(knowledgeBaseService.hybridSearchInLibraries(anyString(), any(), anyInt(), any()))
                .thenThrow(new RuntimeException("db down"));
        script("SCORE: 0.60\n理由：部分切题。");
        OptionalDouble v = judge.relevance("格物平台由几层组成？", "四层。");
        assertThat(v.isPresent()).isTrue();
        assertThat(v.getAsDouble()).isEqualTo(0.60);
    }

    @Test
    void 解析失败降级_empty() {
        script("我不会评分。");
        assertThat(judge.faithfulness("Q", "A").isPresent()).isFalse();
        assertThat(judge.relevance("Q", "A").isPresent()).isFalse();
    }

    @Test
    void 模型异常降级_empty() {
        when(agentService.chatSimple(anyString(), anyString(), eq(null), eq(null), eq(0.0)))
                .thenThrow(new RuntimeException("llm down"));
        assertThat(judge.faithfulness("Q", "A").isPresent()).isFalse();
        assertThat(judge.relevance("Q", "A").isPresent()).isFalse();
    }

    @Test
    void 越界分数截断到01() {
        script("SCORE: 1.5");
        assertThat(judge.relevance("Q", "A").getAsDouble()).isEqualTo(1.0);
        script("SCORE: 0.25");
        assertThat(judge.relevance("Q", "A").getAsDouble()).isEqualTo(0.25);
    }

    @Test
    void faithfulness_语境失败降级_empty() {
        when(knowledgeBaseService.hybridSearchInLibraries(anyString(), any(), anyInt(), any()))
                .thenThrow(new RuntimeException("db down"));
        assertThat(judge.faithfulness("Q", "A").isPresent()).isFalse();
        // 评审调用不应发生（语境都拿不到）
        org.mockito.Mockito.verifyNoInteractions(agentService);
    }

    @Test
    void faithfulness_评审调用带温度0() {
        script("SCORE: 1.00\n理由：一致。");
        judge.faithfulness("Q", "A");
        verify(agentService).chatSimple(contains("【知识库资料】"), contains("SCORE"), eq(null), eq(null), eq(0.0));
    }
}
