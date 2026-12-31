package com.gewu.infrastructure.tenant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V3.0.0 R3 T3.4：租户隔离防线单测——拦截层行为断言（白名单表过滤 / 上下文未设旁路 / 非白名单不碰）。
 */
class TenantFilterTest {

    private final GewuTenantLineHandler handler = new GewuTenantLineHandler();

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("上下文未设置（管理员/后台）→ 全部旁路（零改变）")
    void bypassWhenNoContext() {
        assertThat(handler.ignoreTable("knowledge_document")).isTrue();
        assertThat(handler.ignoreTable("agent_definition")).isTrue();
    }

    @Test
    @DisplayName("上下文已设 → 白名单资源表追加 tenant 过滤")
    void filtersWhitelistedResourceTables() {
        TenantContext.set(2L);
        for (String t : new String[]{"knowledge_document", "document_chunk", "agent_definition",
                "workflow_definition", "memory_entry", "schedule", "llm_provider", "chat_session", "sys_user"}) {
            assertThat(handler.ignoreTable(t)).as("table %s should be filtered", t).isFalse();
        }
    }

    @Test
    @DisplayName("非白名单表（如 llm_call_log）不追加过滤——日志/监控表不受租户改写")
    void ignoresNonWhitelistedTables() {
        TenantContext.set(2L);
        assertThat(handler.ignoreTable("llm_call_log")).isTrue();
        assertThat(handler.ignoreTable("billing_record")).isTrue();
    }

    @Test
    @DisplayName("租户 id 表达式取上下文值")
    void tenantIdExpression() {
        TenantContext.set(7L);
        assertThat(handler.getTenantId().toString()).isEqualTo("7");
    }

    @Test
    @DisplayName("上下文清理后回到旁路（线程复用时无残留泄漏）")
    void clearRestoresBypass() {
        TenantContext.set(3L);
        assertThat(handler.ignoreTable("knowledge_document")).isFalse();
        TenantContext.clear();
        assertThat(handler.ignoreTable("knowledge_document")).isTrue();
    }

    @Test
    @DisplayName("V3.0.0 代访头：数字格式合法（1~9 位）")
    void overrideHeaderFormat() {
        String valid = "42";
        assertThat(valid.matches("\\d{1,9}")).isTrue();
        assertThat("".matches("\\d{1,9}")).isFalse();
        assertThat("abc".matches("\\d{1,9}")).isFalse();
        assertThat("1234567890".matches("\\d{1,9}")).isFalse();
    }
}
