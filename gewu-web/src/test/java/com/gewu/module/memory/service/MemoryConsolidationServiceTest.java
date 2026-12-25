package com.gewu.module.memory.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.client.LangChain4jConfig;
import com.gewu.module.memory.entity.MemoryCandidate;
import com.gewu.module.memory.entity.MemoryEntry;
import com.gewu.module.memory.mapper.MemoryCandidateMapper;
import com.gewu.module.memory.mapper.MemoryEntryMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MA4/MA5 consolidation 单测（V2.23.0）：规则门去重、append-only 退化、替代扫描 protected 硬闸、终态兜底。
 */
@ExtendWith(MockitoExtension.class)
class MemoryConsolidationServiceTest {

    @Mock
    private MemoryCandidateService candidateService;
    @Mock
    private MemoryCandidateMapper candidateMapper;
    @Mock
    private MemoryEntryMapper entryMapper;
    @Mock
    private MemoryService memoryService;
    @Mock
    private LangChain4jConfig langChain4jConfig;

    private MemoryConsolidationService service() {
        return new MemoryConsolidationService(candidateService, candidateMapper, entryMapper,
                memoryService, langChain4jConfig, new ObjectMapper());
    }

    private MemoryCandidate cand(long id, String content, String category, String key) {
        MemoryCandidate c = new MemoryCandidate();
        c.setId(id);
        c.setUserId(1L);
        c.setSessionKind("interactive");
        c.setOrigin("agent");
        c.setContent(content);
        c.setCategory(category);
        c.setSupersessionKey(key);
        c.setStatus("pending");
        return c;
    }

    @Test
    void duplicateCandidatesRejected() {
        when(candidateService.pendingBatch(1L, 20)).thenReturn(List.of(
                cand(1, "用户喜欢简洁回复", "preference", null),
                cand(2, "用户喜欢简洁回复", "preference", null)));
        // 模型不可用 → 退 append-only：去重后剩 1 条晋级
        Map<String, Integer> stat = service().consolidateUser(1L);
        assertThat(stat.get("consumed")).isEqualTo(2);
        assertThat(stat.get("rejected")).isEqualTo(1); // 重复 1 条被规则门否决
        assertThat(stat.get("promoted")).isEqualTo(1);
        verify(candidateMapper).markRejected(2L);
    }

    @Test
    void modelFailureFallsBackToAppendOnly() {
        when(candidateService.pendingBatch(1L, 20)).thenReturn(List.of(
                cand(1, "项目约定 commit 用中文", "decision", "commit-lang")));
        when(langChain4jConfig.getActiveChatModel()).thenThrow(new RuntimeException("llm down"));
        Map<String, Integer> stat = service().consolidateUser(1L);
        // append-only：候选原文直接晋级，不丢
        assertThat(stat.get("promoted")).isEqualTo(1);
        ArgumentCaptor<MemoryEntry> cap = ArgumentCaptor.forClass(MemoryEntry.class);
        verify(entryMapper).insertEntry(cap.capture());
        assertThat(cap.getValue().getContent()).contains("commit 用中文");
        assertThat(cap.getValue().getOrigin()).isEqualTo("agent");
        assertThat(cap.getValue().getSource()).isEqualTo("auto");
        verify(candidateMapper).markPromoted(1L, null);
    }

    @Test
    void invalidModelOutputFallsBackToAppendOnly() {
        when(candidateService.pendingBatch(1L, 20)).thenReturn(List.of(cand(1, "内容A", "fact", null)));
        ChatModel model = org.mockito.Mockito.mock(ChatModel.class);
        when(langChain4jConfig.getActiveChatModel()).thenReturn(model);
        ChatResponse reply = ChatResponse.builder()
                .aiMessage(AiMessage.from("不是JSON"))
                .build();
        when(model.chat(org.mockito.ArgumentMatchers.<dev.langchain4j.data.message.ChatMessage>any())).thenReturn(reply);
        Map<String, Integer> stat = service().consolidateUser(1L);
        assertThat(stat.get("promoted")).isEqualTo(1); // 结构校验失败 → append-only
    }

    @Test
    void validMergePromotesAndRejectsCovered() {
        when(candidateService.pendingBatch(1L, 20)).thenReturn(List.of(
                cand(1, "用户偏好中文回复", "preference", "lang"),
                cand(2, "用户希望回答用中文", "preference", "lang")));
        ChatModel model = org.mockito.Mockito.mock(ChatModel.class);
        when(langChain4jConfig.getActiveChatModel()).thenReturn(model);
        ChatResponse reply = ChatResponse.builder()
                .aiMessage(AiMessage.from(
                        "[{\"category\":\"preference\",\"content\":\"用户偏好中文回复\",\"supersessionKey\":\"lang\"}]"))
                .build();
        when(model.chat(org.mockito.ArgumentMatchers.<dev.langchain4j.data.message.ChatMessage>any())).thenReturn(reply);
        when(candidateMapper.selectBySupersessionKeys(1L, List.of("lang"))).thenReturn(List.of());
        Map<String, Integer> stat = service().consolidateUser(1L);
        assertThat(stat.get("promoted")).isGreaterThanOrEqualTo(1);
        verify(entryMapper, atLeast(1)).insertEntry(any(MemoryEntry.class));
    }

    @Test
    void protectedEntriesNotSuperseded() {
        when(candidateService.pendingBatch(1L, 20)).thenReturn(List.of(
                cand(1, "用户在杭州办公", "fact", "location")));
        ChatModel model = org.mockito.Mockito.mock(ChatModel.class);
        when(langChain4jConfig.getActiveChatModel()).thenReturn(model);
        ChatResponse reply = ChatResponse.builder()
                .aiMessage(AiMessage.from(
                        "[{\"category\":\"fact\",\"content\":\"用户已迁至上海办公\",\"supersessionKey\":\"location\"}]"))
                .build();
        when(model.chat(org.mockito.ArgumentMatchers.<dev.langchain4j.data.message.ChatMessage>any())).thenReturn(reply);
        MemoryEntry old = new MemoryEntry();
        old.setId(99L);
        old.setProtectedFlag(1); // 手写受保护条目
        when(candidateMapper.selectBySupersessionKeys(1L, List.of("location"))).thenReturn(List.of(old));
        service().consolidateUser(1L);
        // protected=1 不被替代：不发生禁用写
        verify(entryMapper, org.mockito.Mockito.never()).update(any(), any());
    }

    @Test
    void normalizeStripsPunctuation() {
        assertThat(MemoryConsolidationService.normalize("用户，喜欢 简洁！"))
                .isEqualTo(MemoryConsolidationService.normalize("用户喜欢简洁"));
    }
}
