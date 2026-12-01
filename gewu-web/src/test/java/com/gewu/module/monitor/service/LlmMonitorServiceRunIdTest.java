package com.gewu.module.monitor.service;

import com.gewu.client.LangChain4jConfig;
import com.gewu.infrastructure.pii.PiiRedactionService;
import com.gewu.infrastructure.redis.RedisCacheService;
import com.gewu.module.monitor.entity.LlmCallLog;
import com.gewu.module.monitor.mapper.LlmCallLogMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * V2.12.0 R2/T2.1 + R3/T3.2：asyncRecordCall runId 透传落库 + 日志摘要脱敏挂点。
 * 验证点：带 runId 重载写入 run_id；旧 11 参重载落 null；摘要经 PiiRedactionService（关闭时恒等）。
 */
class LlmMonitorServiceRunIdTest {

    private LlmCallLogMapper mapper;
    private LlmMonitorService service;

    @BeforeEach
    void setUp() {
        mapper = mock(LlmCallLogMapper.class);
        // PiiRedactionService 默认构造：enabled=false，redact 恒等返回（默认关闭零影响）
        service = new LlmMonitorService(mapper, mock(LangChain4jConfig.class),
                mock(RedisCacheService.class), new PiiRedactionService());
    }

    @Test
    void runId透传落库() {
        service.asyncRecordCall("s-1", "m-1", "agent:master", 10, 20, 5L,
                "success", null, "q", "a", 1L, "turn-uuid");

        ArgumentCaptor<LlmCallLog> captor = ArgumentCaptor.forClass(LlmCallLog.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getRunId()).isEqualTo("turn-uuid");
        assertThat(captor.getValue().getTotalTokens()).isEqualTo(30);
    }

    @Test
    void 旧重载runId为null_兼容零改变() {
        service.asyncRecordCall("s-2", "m-1", null, 1, 2, 3L,
                "success", null, "q", "a", 1L);

        ArgumentCaptor<LlmCallLog> captor = ArgumentCaptor.forClass(LlmCallLog.class);
        verify(mapper).insert(captor.capture());
        assertThat(captor.getValue().getRunId()).isNull();
    }
}
