package com.gewu.module.memory.service;

import com.gewu.module.memory.dto.MemorySearchResult;
import com.gewu.module.memory.entity.MemoryEntry;
import com.gewu.module.memory.mapper.MemoryEntryMapper;
import com.gewu.module.setting.service.ModelProviderService;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * V2.17.x/M-8：记忆信任分层（两档）——保护位生成 / 注入溯源标注 / auto 写入契约。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MemoryTrustTierTest {

    @Mock
    private MemoryEntryMapper mapper;

    @Mock
    private ModelProviderService modelProviderService;

    @Mock
    private EmbeddingModel embeddingModel;

    private MemoryService service;

    @BeforeEach
    void setUp() {
        service = new MemoryService(mapper, modelProviderService, Runnable::run);
        when(modelProviderService.getEmbeddingModel()).thenReturn(embeddingModel);
        when(embeddingModel.embed(anyString()))
                .thenReturn(Response.from(Embedding.from(new float[]{0.1f, 0.2f})));
        when(mapper.countEnabled(anyLong())).thenReturn(1L);
    }

    private MemorySearchResult hit(String source, LocalDateTime created) {
        MemorySearchResult r = new MemorySearchResult();
        r.setId(1L);
        r.setContent("用户偏好深色主题");
        r.setCategory("preference");
        r.setSource(source);
        r.setCreateTime(created);
        r.setUpdateTime(created);
        return r;
    }

    private MemorySearchResult hits(List<MemorySearchResult> hits) {
        return null; // 占位防误用
    }

    @Test
    @DisplayName("create：manual 来源自动置 protected=1")
    void manualSourceProtected() {
        when(mapper.insertEntry(org.mockito.ArgumentMatchers.any(MemoryEntry.class))).thenAnswer(inv -> {
            MemoryEntry e = inv.getArgument(0);
            e.setId(1L);
            return 1;
        });
        when(mapper.selectById(1L)).thenReturn(new MemoryEntry());

        service.create(7L, "我偏好深色主题", "preference", "manual", null, null);

        var captor = org.mockito.ArgumentCaptor.forClass(MemoryEntry.class);
        verify(mapper).insertEntry(captor.capture());
        assertThat(captor.getValue().getProtectedFlag()).isEqualTo(1);
    }

    @Test
    @DisplayName("create：auto 来源 protected=0（可演化）")
    void autoSourceNotProtected() {
        when(mapper.insertEntry(org.mockito.ArgumentMatchers.any(MemoryEntry.class))).thenAnswer(inv -> {
            MemoryEntry e = inv.getArgument(0);
            e.setId(2L);
            return 1;
        });
        when(mapper.selectById(2L)).thenReturn(new MemoryEntry());

        service.create(7L, "用户喜欢简洁回复", "preference", "auto", null, null);

        var captor = org.mockito.ArgumentCaptor.forClass(MemoryEntry.class);
        verify(mapper).insertEntry(captor.capture());
        assertThat(captor.getValue().getProtectedFlag()).isEqualTo(0);
    }

    @Test
    @DisplayName("注入溯源：manual 条目标 [preference·手动]")
    void injectionLabelsManual() {
        when(mapper.searchSimilarInMemory(anyString(), eq(7L), isNull(), anyDouble(), anyInt(), anyInt()))
                .thenReturn(List.of(hit("manual", LocalDateTime.of(2026, 12, 15, 10, 0))));
        when(mapper.searchByKeyword(eq(7L), isNull(), anyList(), anyInt())).thenReturn(List.of());

        String ctx = service.buildInjectionContext(7L, "我的偏好是什么", null, 5, 800);

        assertThat(ctx).contains("[preference·手动]");
        assertThat(ctx).doesNotContain("自动沉淀");
    }

    @Test
    @DisplayName("注入溯源：auto 条目标 [preference·自动沉淀 MM-DD]")
    void injectionLabelsAuto() {
        when(mapper.searchSimilarInMemory(anyString(), eq(7L), isNull(), anyDouble(), anyInt(), anyInt()))
                .thenReturn(List.of(hit("auto", LocalDateTime.of(2026, 12, 15, 10, 0))));
        when(mapper.searchByKeyword(eq(7L), isNull(), anyList(), anyInt())).thenReturn(List.of());

        String ctx = service.buildInjectionContext(7L, "我的偏好是什么", null, 5, 800);

        assertThat(ctx).contains("[preference·自动沉淀 12-15]");
    }

    @Test
    @DisplayName("auto 写入契约守卫：auto 流程不可改写 protected 条目（服务层守卫方法）")
    void autoCannotRewriteProtected() {
        MemoryEntry protectedEntry = new MemoryEntry();
        protectedEntry.setId(9L);
        protectedEntry.setUserId(7L);
        protectedEntry.setSource("manual");
        protectedEntry.setProtectedFlag(1);
        when(mapper.selectById(9L)).thenReturn(protectedEntry);

        // 守卫语义：auto 来源的写入针对 protected 条目必须被拒绝
        assertThat(service.canAutoRewrite(7L, 9L)).isFalse();
    }

    @Test
    @DisplayName("auto 写入契约守卫：auto 来源条目可演化")
    void autoCanRewriteOwnTier() {
        MemoryEntry autoEntry = new MemoryEntry();
        autoEntry.setId(10L);
        autoEntry.setUserId(7L);
        autoEntry.setSource("auto");
        autoEntry.setProtectedFlag(0);
        autoEntry.setEnabled(1);
        when(mapper.selectById(10L)).thenReturn(autoEntry);

        assertThat(service.canAutoRewrite(7L, 10L)).isTrue();
    }
}
