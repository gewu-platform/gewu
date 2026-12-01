package com.gewu.module.chat.service;

import com.gewu.client.LangChain4jConfig;
import com.gewu.module.chat.entity.TokenUsage;
import com.gewu.module.chat.mapper.TokenUsageMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * V2.12.0 R2/T2.1：recordUsage runId 透传落库。
 * 验证点：带 runId 重载写入 run_id 列；旧 6 参重载 run_id 落 null（兼容零改变）。
 */
class TokenUsageServiceRunIdTest {

    private TokenUsageMapper mapper;
    private TokenUsageService service;

    @BeforeEach
    void setUp() {
        mapper = mock(TokenUsageMapper.class);
        service = new TokenUsageService(mapper, mock(LangChain4jConfig.class));
    }

    @Test
    void runId写入实体() {
        service.recordUsage("s-1", 10L, "deepseek-chat", 100, 50, 0, "run-abc");

        ArgumentCaptor<TokenUsage> captor = ArgumentCaptor.forClass(TokenUsage.class);
        verify(mapper).insert(captor.capture());
        TokenUsage saved = captor.getValue();
        assertThat(saved.getRunId()).isEqualTo("run-abc");
        assertThat(saved.getSessionId()).isEqualTo("s-1");
        assertThat(saved.getTotalTokens()).isEqualTo(150);
        assertThat(saved.getCost()).isNotNull();
    }

    @Test
    void 旧重载runId为null_兼容零改变() {
        service.recordUsage("s-2", 11L, "deepseek-chat", 10, 5, 0);

        ArgumentCaptor<TokenUsage> captor = ArgumentCaptor.forClass(TokenUsage.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getRunId()).isNull();
        assertThat(captor.getValue().getTotalTokens()).isEqualTo(15);
    }
}
