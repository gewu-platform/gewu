package com.gewu.module.agent.registry;

import com.gewu.module.agent.definition.AgentConfig;
import com.gewu.module.agent.definition.AgentDefinition;
import com.gewu.module.agent.entity.AgentDefinitionEntity;
import com.gewu.module.agent.mapper.AgentDefinitionMapper;
import com.gewu.module.agent.tools.ToolRegistry;
import dev.langchain4j.agent.tool.ToolSpecification;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * V2.11.0 R3/T3.1：Agent 定义级工具白名单（null 全量兼容 / 非空仅允许列表内 / 派发子 Agent 同步生效）。
 */
class AgentToolWhitelistTest {

    private ToolRegistry toolRegistry;
    private AgentRegistry registry;

    @BeforeEach
    void setUp() {
        toolRegistry = mock(ToolRegistry.class);
        registry = new AgentRegistry(mock(AgentDefinitionMapper.class),
                mock(com.gewu.module.workflow.mapper.DefinitionVersionSnapshotMapper.class), toolRegistry,
                new com.fasterxml.jackson.databind.ObjectMapper());
    }

    private ToolSpecification spec(String name) {
        return ToolSpecification.builder().name(name).description(name).build();
    }

    private AgentDefinition def(List<String> toolIds, List<String> allowedTools) {
        return AgentDefinition.builder()
                .id("a-1").name("A")
                .toolIds(toolIds)
                .config(AgentConfig.builder().allowedTools(allowedTools).build())
                .build();
    }

    @Test
    void 白名单为空_沿用既有toolIds全量语义() {
        AgentDefinition definition = def(List.of("search", "calculator"), null);
        registry.register(definition);
        when(toolRegistry.getSpecifications(any())).thenReturn(List.of(spec("search"), spec("calculator")));
        when(toolRegistry.getSpecifications(definition.getToolIds()))
                .thenReturn(List.of(spec("search"), spec("calculator")));

        List<String> names = registry.getToolSpecifications("a-1").stream().map(ToolSpecification::name).toList();
        assertThat(names).containsExactly("search", "calculator");
        assertThat(registry.isToolAllowed(def(List.of("search"), null), "search")).isTrue();
    }

    @Test
    void 白名单非空_仅列表内工具对LLM可见() {
        AgentDefinition definition = def(List.of("search", "calculator", "write_file"),
                List.of("calculator", "not_registered"));
        when(toolRegistry.getSpecifications(definition.getToolIds()))
                .thenReturn(List.of(spec("search"), spec("calculator"), spec("write_file")));
        // registry.get() 走缓存：先注册再取
        registry.register(definition);
        when(toolRegistry.getSpecifications(definition.getToolIds()))
                .thenReturn(List.of(spec("search"), spec("calculator"), spec("write_file")));

        List<String> names = registry.getToolSpecifications("a-1").stream().map(ToolSpecification::name).toList();
        assertThat(names).containsExactly("calculator");
    }

    @Test
    void 执行前复核_白名单外工具与未绑定工具均拒绝() {
        AgentDefinition definition = def(List.of("search", "calculator"), List.of("calculator"));
        assertThat(registry.isToolAllowed(definition, "calculator")).isTrue();
        assertThat(registry.isToolAllowed(definition, "search")).isFalse();
        assertThat(registry.isToolAllowed(definition, "write_file")).isFalse();
    }

    @Test
    void 派发子Agent_执行规格同样受子定义白名单约束() {
        AgentDefinition worker = def(List.of("search", "calculator"), List.of("search"));
        registry.register(worker);
        when(toolRegistry.getSpecifications(worker.getToolIds()))
                .thenReturn(List.of(spec("search"), spec("calculator")));

        List<String> names = registry.getToolSpecifications("a-1").stream().map(ToolSpecification::name).toList();
        assertThat(names).containsExactly("search");
        assertThat(registry.isToolAllowed(worker, "calculator")).isFalse();
    }
}
