package com.gewu.module.knowledge.service;

import com.gewu.module.knowledge.entity.DocumentChunk;
import com.gewu.module.knowledge.mapper.DocumentChunkMapper;
import com.gewu.module.knowledge.search.ChineseTokenizer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.10.0 R2：ChunkTokenReindexService 单测（纯 Mockito，无 Spring 上下文）
 */
class ChunkTokenReindexServiceTest {

    private DocumentChunkMapper chunkMapper;
    private ChunkTokenReindexService service;

    @BeforeEach
    void setUp() {
        chunkMapper = mock(DocumentChunkMapper.class);
        service = new ChunkTokenReindexService(chunkMapper);
    }

    private DocumentChunk chunk(long id, String content) {
        DocumentChunk c = new DocumentChunk();
        c.setId(id);
        c.setContent(content);
        return c;
    }

    @Test
    void 无待回填行时不执行更新() {
        when(chunkMapper.selectWithoutTokens(anyLong(), anyInt())).thenReturn(List.of());

        service.reindexAsync();

        verify(chunkMapper, never()).updateContentTokens(anyLong(), anyString());
        assertThat(service.isRunning()).isFalse();
    }

    @Test
    void 按内容分词回填且游标推进() {
        DocumentChunk c1 = chunk(1L, "格物是一个个人AI助手");
        DocumentChunk c2 = chunk(2L, "Weight 175g model");
        when(chunkMapper.selectWithoutTokens(0L, ChunkTokenReindexService.BATCH_SIZE))
                .thenReturn(List.of(c1, c2));
        when(chunkMapper.selectWithoutTokens(2L, ChunkTokenReindexService.BATCH_SIZE))
                .thenReturn(List.of());
        when(chunkMapper.updateContentTokens(anyLong(), anyString())).thenReturn(1);

        service.reindexAsync();

        InOrder order = inOrder(chunkMapper);
        order.verify(chunkMapper).selectWithoutTokens(0L, ChunkTokenReindexService.BATCH_SIZE);
        order.verify(chunkMapper).updateContentTokens(1L, ChineseTokenizer.tokenize("格物是一个个人AI助手"));
        order.verify(chunkMapper).updateContentTokens(2L, ChineseTokenizer.tokenize("Weight 175g model"));
        order.verify(chunkMapper).selectWithoutTokens(2L, ChunkTokenReindexService.BATCH_SIZE);
        order.verifyNoMoreInteractions();
        assertThat(service.isRunning()).isFalse();
    }

    @Test
    void 空内容回填空串使其退出待回填集() {
        when(chunkMapper.selectWithoutTokens(anyLong(), anyInt()))
                .thenReturn(List.of(chunk(7L, "   ")))
                .thenReturn(List.of());

        service.reindexAsync();

        verify(chunkMapper).updateContentTokens(7L, "");
    }

    @Test
    void 批量超过一批时分批处理() {
        List<DocumentChunk> first = new java.util.ArrayList<>();
        for (long i = 1; i <= ChunkTokenReindexService.BATCH_SIZE; i++) {
            first.add(chunk(i, "内容" + i));
        }
        when(chunkMapper.selectWithoutTokens(0L, ChunkTokenReindexService.BATCH_SIZE)).thenReturn(first);
        when(chunkMapper.selectWithoutTokens((long) ChunkTokenReindexService.BATCH_SIZE, ChunkTokenReindexService.BATCH_SIZE))
                .thenReturn(List.of(chunk(201L, "尾批")));
        when(chunkMapper.selectWithoutTokens(201L, ChunkTokenReindexService.BATCH_SIZE)).thenReturn(List.of());
        when(chunkMapper.updateContentTokens(anyLong(), anyString())).thenReturn(1);

        service.reindexAsync();

        verify(chunkMapper, times(ChunkTokenReindexService.BATCH_SIZE + 1)).updateContentTokens(anyLong(), anyString());
        // 游标按批内最大 id 推进
        verify(chunkMapper).selectWithoutTokens((long) ChunkTokenReindexService.BATCH_SIZE, ChunkTokenReindexService.BATCH_SIZE);
    }

    @Test
    void countPending返回待回填数量() {
        when(chunkMapper.countWithoutTokens()).thenReturn(42L);

        assertThat(service.countPending()).isEqualTo(42L);
    }

    @Test
    void 异常时兜住并复位运行标记() {
        when(chunkMapper.selectWithoutTokens(anyLong(), anyInt()))
                .thenThrow(new RuntimeException("db down"));

        service.reindexAsync();

        verify(chunkMapper, never()).updateContentTokens(anyLong(), anyString());
        assertThat(service.isRunning()).isFalse();
    }
}
