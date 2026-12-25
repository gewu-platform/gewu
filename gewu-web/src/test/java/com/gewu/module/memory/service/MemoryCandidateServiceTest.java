package com.gewu.module.memory.service;

import com.gewu.module.memory.entity.MemoryCandidate;
import com.gewu.module.memory.mapper.MemoryCandidateMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * MA2/MA3 门控单测（V2.23.0）：session-kind 门控 + origin 保守分类 + 截断 + 静默降级。
 */
@ExtendWith(MockitoExtension.class)
class MemoryCandidateServiceTest {

    @Mock
    private MemoryCandidateMapper candidateMapper;

    @InjectMocks
    private MemoryCandidateService service;

    @Test
    void cronSessionRejected() {
        Long id = service.submit(1L, null, "s1", "cron", "agent", "内容", "fact", null);
        assertThat(id).isNull();
        verify(candidateMapper, never()).insert(any(MemoryCandidate.class));
    }

    @Test
    void subagentSessionRejected() {
        Long id = service.submit(1L, null, "s1", "subagent", "agent", "内容", "fact", null);
        assertThat(id).isNull();
        verify(candidateMapper, never()).insert(any(MemoryCandidate.class));
    }

    @Test
    void systemOriginRejected() {
        Long id = service.submit(1L, null, "s1", "interactive", "system", "运行时指令", "fact", null);
        assertThat(id).isNull();
        verify(candidateMapper, never()).insert(any(MemoryCandidate.class));
    }

    @Test
    void blankOriginDefaultsToUntrusted() {
        service.submit(1L, null, "s1", "interactive", null, "内容", "fact", null);
        ArgumentCaptor<MemoryCandidate> cap = ArgumentCaptor.forClass(MemoryCandidate.class);
        verify(candidateMapper).insert(cap.capture());
        assertThat(cap.getValue().getOrigin()).isEqualTo("untrusted");
    }

    @Test
    void longContentTruncated() {
        String big = "x".repeat(600);
        service.submit(1L, null, "s1", "interactive", "agent", big, "fact", null);
        ArgumentCaptor<MemoryCandidate> cap = ArgumentCaptor.forClass(MemoryCandidate.class);
        verify(candidateMapper).insert(cap.capture());
        assertThat(cap.getValue().getContent()).hasSize(500);
    }

    @Test
    void insertFailureReturnsNullQuietly() {
        org.mockito.Mockito.when(candidateMapper.insert(any(MemoryCandidate.class)))
                .thenThrow(new RuntimeException("db down"));
        Long id = service.submit(1L, null, "s1", "interactive", "agent", "内容", "fact", null);
        assertThat(id).isNull(); // 静默降级，不抛出
    }
}
