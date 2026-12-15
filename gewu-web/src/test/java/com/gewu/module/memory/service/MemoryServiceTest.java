package com.gewu.module.memory.service;

import com.gewu.module.memory.dto.MemorySearchResult;
import com.gewu.module.memory.entity.MemoryEntry;
import com.gewu.module.memory.mapper.MemoryEntryMapper;
import com.gewu.module.setting.service.ModelProviderService;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R4 T4.1~T4.3：记忆服务单测（纯 Mockito，无 Spring / DB）
 *
 * <p>重点覆盖：双路 RRF 融合、嵌入 401 降级、关键词路异常隔离、
 * 增改删与 enabled 过滤、注入预算截断。</p>
 */
class MemoryServiceTest {

    private MemoryEntryMapper mapper;
    private ModelProviderService modelProviderService;
    private EmbeddingModel embeddingModel;
    private MemoryService service;

    @BeforeEach
    void setUp() {
        mapper = mock(MemoryEntryMapper.class);
        modelProviderService = mock(ModelProviderService.class);
        embeddingModel = mock(EmbeddingModel.class);
        when(modelProviderService.getEmbeddingModel()).thenReturn(embeddingModel);
        // 直接执行器：异步任务在测试线程内同步完成，便于断言
        service = new MemoryService(mapper, modelProviderService, Runnable::run);
    }

    private MemorySearchResult hit(long id, String content) {
        MemorySearchResult r = new MemorySearchResult();
        r.setId(id);
        r.setContent(content);
        r.setCategory("fact");
        r.setSource("manual");
        r.setHitCount(1);
        r.setUpdateTime(LocalDateTime.now());
        return r;
    }

    private void embedVector(float... values) {
        // EmbeddingModel.embed(String) 为默认接口方法；Mockito mock 会拦截它，
        // 必须直接打桩而不是打在 embedAll 上。
        when(embeddingModel.embed(anyString()))
                .thenReturn(Response.from(Embedding.from(values)));
    }

    @Test
    void 双路召回经rrf融合并去重() {
        embedVector(0.1f, 0.2f);
        // 向量路 [2,3]；关键词路 [1,2]：2 双路命中应排第一
        when(mapper.searchSimilarInMemory(anyString(), eq(7L), isNull(), anyDouble(), anyInt(), anyInt()))
                .thenReturn(List.of(hit(2L, "记忆2"), hit(3L, "记忆3")));
        when(mapper.searchByKeyword(eq(7L), isNull(), anyList(), anyInt()))
                .thenReturn(List.of(hit(1L, "记忆1"), hit(2L, "记忆2")));

        List<MemorySearchResult> results = service.search(7L, "项目偏好", 5);

        assertThat(results).extracting(MemorySearchResult::getId).containsExactly(2L, 1L, 3L);
        verify(mapper).searchSimilarInMemory(anyString(), eq(7L), isNull(), anyDouble(), anyInt(), anyInt());
        verify(mapper).searchByKeyword(eq(7L), isNull(), anyList(), anyInt());
    }

    @Test
    void 嵌入服务401时向量路降级关键词路照常返回() {
        when(embeddingModel.embed(anyString())).thenThrow(new RuntimeException("HTTP 401 Unauthorized"));
        when(mapper.searchByKeyword(eq(7L), isNull(), anyList(), anyInt()))
                .thenReturn(List.of(hit(5L, "关键词命中")));

        List<MemorySearchResult> results = service.search(7L, "我的偏好", 5);

        assertThat(results).extracting(MemorySearchResult::getId).containsExactly(5L);
        verify(mapper, never()).searchSimilarInMemory(anyString(), anyLong(), isNull(), anyDouble(), anyInt(), anyInt());
    }

    @Test
    void 关键词路异常时向量路仍返回结果() {
        embedVector(0.1f, 0.2f);
        when(mapper.searchSimilarInMemory(anyString(), eq(7L), isNull(), anyDouble(), anyInt(), anyInt()))
                .thenReturn(List.of(hit(9L, "向量命中")));
        when(mapper.searchByKeyword(eq(7L), isNull(), anyList(), anyInt()))
                .thenThrow(new RuntimeException("relation does not exist"));

        List<MemorySearchResult> results = service.search(7L, "决策记录", 5);

        assertThat(results).extracting(MemorySearchResult::getId).containsExactly(9L);
    }

    @Test
    void 新增修改删除走本人维度且异步重算向量() {
        embedVector(0.1f, 0.2f);
        when(mapper.insertEntry(org.mockito.ArgumentMatchers.any(MemoryEntry.class))).thenAnswer(inv -> {
            MemoryEntry e = inv.getArgument(0);
            e.setId(42L);
            return 1;
        });
        MemoryEntry stored = new MemoryEntry();
        stored.setId(42L);
        stored.setUserId(7L);
        stored.setContent("我偏好深色主题");
        stored.setEnabled(1);
        when(mapper.selectById(42L)).thenReturn(stored);

        MemoryEntry created = service.create(7L, "我偏好深色主题", "preference", "manual", null, "s-1");

        ArgumentCaptor<MemoryEntry> captor = ArgumentCaptor.forClass(MemoryEntry.class);
        verify(mapper).insertEntry(captor.capture());
        assertThat(captor.getValue().getEmbeddingStatus()).isEqualTo("pending");
        assertThat(captor.getValue().getEnabled()).isEqualTo(1);
        assertThat(captor.getValue().getSource()).isEqualTo("manual");
        verify(mapper).updateEmbedding(42L, "[0.1,0.2]", 2);

        when(mapper.updateContent(42L, 7L, "我偏好浅色主题", "preference")).thenReturn(1);
        assertThat(service.updateContent(7L, 42L, "我偏好浅色主题", "preference")).isTrue();
        verify(mapper, times(2)).updateEmbedding(42L, "[0.1,0.2]", 2);

        when(mapper.updateEnabled(42L, 7L, 0)).thenReturn(1);
        assertThat(service.updateEnabled(7L, 42L, false)).isTrue();

        when(mapper.deleteByUser(42L, 7L)).thenReturn(1).thenReturn(0);
        assertThat(service.delete(7L, 42L)).isTrue();
        assertThat(service.delete(8L, 42L)).isFalse(); // 非本人：mapper 带 user_id 守卫
        assertThatThrownBy(() -> service.create(7L, "  ", "fact", "manual", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 向量重算失败标failed且不抛给主流程() {
        when(embeddingModel.embed(anyString())).thenThrow(new RuntimeException("HTTP 401 Unauthorized"));
        when(mapper.insertEntry(org.mockito.ArgumentMatchers.any(MemoryEntry.class))).thenAnswer(inv -> {
            MemoryEntry e = inv.getArgument(0);
            e.setId(43L);
            return 1;
        });
        MemoryEntry stored = new MemoryEntry();
        stored.setId(43L);
        stored.setUserId(7L);
        stored.setContent("失败条目");
        stored.setEnabled(1);
        when(mapper.selectById(43L)).thenReturn(stored);

        MemoryEntry created = service.create(7L, "失败条目", "fact", "manual", null, null);

        assertThat(created.getId()).isEqualTo(43L);
        verify(mapper).markEmbeddingFailed(43L);
        verify(mapper, never()).updateEmbedding(eq(43L), anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void 注入上下文受800字预算约束且无启用记忆时不注入() {
        when(mapper.countEnabled(7L)).thenReturn(1L);
        embedVector(0.1f, 0.2f);
        StringBuilder longContent = new StringBuilder();
        for (int i = 0; i < 300; i++) {
            longContent.append('记');
        }
        java.util.List<MemorySearchResult> hits = new java.util.ArrayList<>();
        for (long i = 1; i <= 5; i++) {
            hits.add(hit(i, longContent.toString()));
        }
        when(mapper.searchSimilarInMemory(anyString(), eq(7L), isNull(), anyDouble(), anyInt(), anyInt())).thenReturn(hits);
        when(mapper.searchByKeyword(eq(7L), isNull(), anyList(), anyInt())).thenReturn(List.of());

        String context = service.buildInjectionContext(7L, "我的偏好", null, 5, 800);

        assertThat(context).isNotNull().startsWith("【长期记忆】");
        assertThat(context.length()).isLessThanOrEqualTo(800);

        when(mapper.countEnabled(8L)).thenReturn(0L);
        assertThat(service.buildInjectionContext(8L, "我的偏好", null, 5, 800)).isNull();
        verify(mapper, times(1)).searchSimilarInMemory(anyString(), anyLong(), isNull(), anyDouble(), anyInt(), anyInt());
    }
}
