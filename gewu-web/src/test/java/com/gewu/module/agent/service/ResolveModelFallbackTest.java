package com.gewu.module.agent.service;

import com.gewu.client.LangChain4jConfig;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.14.0 T2.2：模型失效回退——绑定 modelId 不存在/已停用 → 回退激活模型 + 告警，
 * 不再抛 IllegalArgumentException（原硬断裂：绑定模型下线后 Agent 整体不可用）。
 */
class ResolveModelFallbackTest {

    private String invokeResolveModel(AgentService service, String modelId) throws Exception {
        Method m = AgentService.class.getDeclaredMethod("resolveModel", String.class);
        m.setAccessible(true);
        return (String) m.invoke(service, modelId);
    }

    @Test
    void 绑定模型失效_回退激活模型而非抛错() throws Exception {
        AgentService stub = org.mockito.Mockito.mock(AgentService.class,
                org.mockito.Mockito.withSettings().defaultAnswer(org.mockito.Mockito.CALLS_REAL_METHODS));
        LangChain4jConfig config = new LangChain4jConfig();
        config.setActiveModel("active-model");
        // models 里只有 active-model，绑定模型 ghost 不在池中
        config.getModels().put("active-model", new LangChain4jConfig.ModelConfig());
        ReflectionTestUtils.setField(stub, "langChain4jConfig", config);

        assertThat(invokeResolveModel(stub, "ghost-model")).isEqualTo("active-model");
    }

    @Test
    void 绑定模型存在_原样返回() throws Exception {
        AgentService stub = org.mockito.Mockito.mock(AgentService.class,
                org.mockito.Mockito.withSettings().defaultAnswer(org.mockito.Mockito.CALLS_REAL_METHODS));
        LangChain4jConfig config = new LangChain4jConfig();
        config.setActiveModel("active-model");
        config.getModels().put("active-model", new LangChain4jConfig.ModelConfig());
        config.getModels().put("bound-model", new LangChain4jConfig.ModelConfig());
        ReflectionTestUtils.setField(stub, "langChain4jConfig", config);

        assertThat(invokeResolveModel(stub, "bound-model")).isEqualTo("bound-model");
    }

    @Test
    void 未绑定_激活模型() throws Exception {
        AgentService stub = org.mockito.Mockito.mock(AgentService.class,
                org.mockito.Mockito.withSettings().defaultAnswer(org.mockito.Mockito.CALLS_REAL_METHODS));
        LangChain4jConfig config = new LangChain4jConfig();
        config.setActiveModel("active-model");
        config.getModels().put("active-model", new LangChain4jConfig.ModelConfig());
        ReflectionTestUtils.setField(stub, "langChain4jConfig", config);

        assertThat(invokeResolveModel(stub, null)).isEqualTo("active-model");
        assertThat(invokeResolveModel(stub, "  ")).isEqualTo("active-model");
    }
}
