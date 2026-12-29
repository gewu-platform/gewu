package com.gewu.module.audit.service;

import com.gewu.module.audit.entity.AuditLog;
import com.gewu.module.audit.mapper.AuditLogMapper;
import com.gewu.infrastructure.security.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * V2.21.0/C2.2：审计覆盖逐类核验——掩码、旁路失败、IP、actor 解析的单测锚定。
 *
 * <p>背景：C2.2 验收要求「逐类抽查可验证」——覆盖面核验靠代码走查
 * （agent/provider/plugin/risk/session/schedule 六类 20 个调用点），
 * 本测试锚定审计服务的核心安全语义，防止后续改动静默破坏。</p>
 */
class AuditServiceC22Test {

    private AuditLogMapper mapper;
    private ClientIpResolver ipResolver;
    private AuditService service;

    @BeforeEach
    void setUp() {
        mapper = mock(AuditLogMapper.class);
        ipResolver = mock(ClientIpResolver.class);
        service = new AuditService(mapper, mock(com.gewu.module.user.mapper.UserMapper.class), ipResolver);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private void loginAs(String username) {
        var auth = new UsernamePasswordAuthenticationToken(
                username, "n/a", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @Test
    @DisplayName("记录成功：actor/action/target/detail/success 逐字段落库")
    void recordPersistsAllFields() {
        loginAs("admin");
        service.record("agent.create", "agent_definition", "42",
                Map.of("name", "助手A"), true);

        ArgumentCaptor<AuditLog> cap = ArgumentCaptor.forClass(AuditLog.class);
        verify(mapper).insert(cap.capture());
        AuditLog row = cap.getValue();
        assertThat(row.getActor()).isEqualTo("admin");
        assertThat(row.getAction()).isEqualTo("agent.create");
        assertThat(row.getTargetType()).isEqualTo("agent_definition");
        assertThat(row.getTargetId()).isEqualTo("42");
        assertThat(row.getDetail()).contains("name=助手A");
        assertThat(row.getSuccess()).isEqualTo(1);
        assertThat(row.getCreateTime()).isNotNull();
    }

    @Test
    @DisplayName("C2.3 掩码：疑似密钥键的值一律 ***（不落明文）")
    void secretValuesMasked() {
        service.record("provider.update", "llm_provider", "1",
                Map.of("name", "主模型", "apiSpecialKey", "sk-real-secret-123"), true);

        ArgumentCaptor<AuditLog> cap = ArgumentCaptor.forClass(AuditLog.class);
        verify(mapper).insert(cap.capture());
        String detail = cap.getValue().getDetail();
        assertThat(detail).contains("apiSpecialKey=***");
        assertThat(detail).doesNotContain("sk-real-secret-123");
    }

    @Test
    @DisplayName("掩码键名匹配不区分大小写（ApiKey/apiKey 均掩码）")
    void secretHintCaseInsensitive() {
        service.record("test", "x", "1",
                Map.of("ApiKey", "value1", "PASSWORD", "value2"), true);
        ArgumentCaptor<AuditLog> cap = ArgumentCaptor.forClass(AuditLog.class);
        verify(mapper).insert(cap.capture());
        String detail = cap.getValue().getDetail();
        assertThat(detail).contains("ApiKey=***").contains("PASSWORD=***");
    }

    @Test
    @DisplayName("旁路失败：落库异常只 WARN 不上抛（审计不阻断业务）")
    void insertFailureDoesNotThrow() {
        doThrow(new RuntimeException("db down")).when(mapper).insert(any(AuditLog.class));
        service.record("agent.delete", "agent_definition", "7", null, true);
        // 不抛异常即通过；业务主流程不受影响
        verify(mapper).insert(any(AuditLog.class));
    }

    @Test
    @DisplayName("detail 超长截断 2000 字符防大对象落库")
    void detailTruncated() {
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 3000; i++) {
            big.append('x');
        }
        service.record("test", "x", "1", big.toString(), true);
        ArgumentCaptor<AuditLog> cap = ArgumentCaptor.forClass(AuditLog.class);
        verify(mapper).insert(cap.capture());
        assertThat(cap.getValue().getDetail()).startsWith("x".repeat(2000)).endsWith("...(truncated)");
    }

    @Test
    @DisplayName("HTTP 上下文：IP 取自 ClientIpResolver；无认证 → actor=anonymous")
    void httpContextResolution() {
        var request = mock(HttpServletRequest.class);
        when(ipResolver.resolve(request)).thenReturn("203.0.113.9");

        service.record(request, "session.clear", "chat_session", "3", null, false);

        ArgumentCaptor<AuditLog> cap = ArgumentCaptor.forClass(AuditLog.class);
        verify(mapper).insert(cap.capture());
        AuditLog row = cap.getValue();
        assertThat(row.getIp()).isEqualTo("203.0.113.9");
        assertThat(row.getActor()).isEqualTo("anonymous");
        assertThat(row.getSuccess()).isEqualTo(0);
    }

    @Test
    @DisplayName("非 HTTP 上下文（定时任务）：ip 为 null 不抛异常")
    void nonHttpContextOk() {
        service.record("task.timeout", "task_runtime", "run-1", null, false);
        ArgumentCaptor<AuditLog> cap = ArgumentCaptor.forClass(AuditLog.class);
        verify(mapper).insert(cap.capture());
        assertThat(cap.getValue().getIp()).isNull();
    }
}
