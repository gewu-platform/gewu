package com.gewu.module.agent.support;

import com.gewu.module.agent.definition.AgentConfig;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R5/T5.1+T5.2：知识绑定优先级链 + 库级聚合与去重。
 */
class AgentKnowledgeScopeResolverTest {

    private KnowledgeBaseService knowledgeBaseService;
    private AgentKnowledgeScopeResolver resolver;

    @BeforeEach
    void setUp() {
        knowledgeBaseService = mock(KnowledgeBaseService.class);
        resolver = new AgentKnowledgeScopeResolver(knowledgeBaseService);
    }

    @Test
    void 请求未传绑定时_回落Agent定义级文档绑定() {
        AgentConfig config = AgentConfig.builder().knowledgeDocumentIds(List.of(11L, 12L)).build();

        AgentKnowledgeScopeResolver.KnowledgeScope scope = resolver.resolve(null, null, config);

        assertThat(scope.getSource()).isEqualTo("agent");
        assertThat(scope.getDocumentIds()).containsExactly(11L, 12L);
    }

    @Test
    void 请求显式绑定优先_定义绑定不覆盖用户意图() {
        AgentConfig config = AgentConfig.builder()
                .knowledgeDocumentIds(List.of(11L))
                .knowledgeBaseIds(List.of("default"))
                .build();

        AgentKnowledgeScopeResolver.KnowledgeScope scope = resolver.resolve(List.of(99L), null, config);

        assertThat(scope.getSource()).isEqualTo("request");
        assertThat(scope.getDocumentIds()).containsExactly(99L);
        // 请求分支不应触发定义级库聚合
        verify(knowledgeBaseService, org.mockito.Mockito.never()).resolveLibraryDocumentIds(anyBases());
    }

    private static List<String> anyBases() {
        return org.mockito.ArgumentMatchers.anyList();
    }

    @Test
    void 库级绑定聚合全部文档_与文档级ID合并去重() {
        when(knowledgeBaseService.resolveLibraryDocumentIds(List.of("default")))
                .thenReturn(List.of(12L, 13L, 14L));
        AgentConfig config = AgentConfig.builder()
                .knowledgeDocumentIds(List.of(11L, 12L))
                .knowledgeBaseIds(List.of("default"))
                .build();

        AgentKnowledgeScopeResolver.KnowledgeScope scope = resolver.resolve(null, null, config);

        assertThat(scope.getDocumentIds()).containsExactly(11L, 12L, 13L, 14L);
        assertThat(scope.getKnowledgeBaseIds()).containsExactly("default");
    }

    @Test
    void 请求级库绑定同样聚合() {
        when(knowledgeBaseService.resolveLibraryDocumentIds(List.of("default")))
                .thenReturn(List.of(7L, 8L));

        AgentKnowledgeScopeResolver.KnowledgeScope scope = resolver.resolve(null, List.of("default"), null);

        assertThat(scope.getSource()).isEqualTo("request");
        assertThat(scope.getDocumentIds()).containsExactly(7L, 8L);
    }

    @Test
    void 无绑定时保持旧行为_不注入() {
        AgentKnowledgeScopeResolver.KnowledgeScope scope = resolver.resolve(null, null, AgentConfig.builder().build());

        assertThat(scope.getSource()).isEqualTo("default");
        assertThat(scope.getDocumentIds()).isEmpty();
        assertThat(scope.getKnowledgeBaseIds()).isEmpty();
    }
}
