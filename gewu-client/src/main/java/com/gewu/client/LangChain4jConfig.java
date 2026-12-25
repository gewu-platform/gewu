package com.gewu.client;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LangChain4j Spring Boot 多模型配置类
 * 
 * 火山引擎 / 百炼等均使用 OpenAI 兼容的 /chat/completions 端点
 * OpenAiChatModel 可直接使用，无需自定义适配器
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "langchain4j")
public class LangChain4jConfig {

    /**
     * 当前激活的模型 ID
     */
    private String activeModel = "volc-lite-endpoint";

    /**
     * 多模型配置 key: 模型 ID, value: 模型配置。
     * P1/mid-04：volatile + ConcurrentHashMap——refresh 采用「构建新 map 整体替换引用」
     * （copy-on-write），请求线程读旧快照不中断，避免 clear/putAll 中间态读到空/半成品。
     */
    private volatile Map<String, ModelConfig> models = new ConcurrentHashMap<>();

    /**
     * ChatModel 缓存池
     */
    private final Map<String, ChatModel> chatClientCache = new ConcurrentHashMap<>();

    /**
     * StreamingChatModel 缓存池
     */
    private final Map<String, StreamingChatModel> streamingCache = new ConcurrentHashMap<>();

    @Data
    public static class ModelConfig {

        /**
         * 服务商类型：volcengine / aliyun / openai
         */
        private String provider;

        /**
         * API Base URL（火山引擎为 https://ark.cn-beijing.volces.com/api/v3）
         */
        private String baseUrl;

        /**
         * API Key
         */
        private String apiKey;

        /**
         * 模型名称（火山引擎为端点 ID，如 ep-xxx）
         */
        private String modelName;

        /**
         * 随机性 (0-2)
         */
        private Double temperature = 0.7;

        /**
         * 最大生成 token 数（控制回复长度，默认 4096）。
         * V2.13.1：1024 会导致中文长回答被硬接断（≈795 字即触顶），半句照常落库。
         */
        private Integer maxTokens = 4096;

        /**
         * 模型能力标记（V2.5.0 M1.3）：text=纯文本 / multimodal=支持图片输入。
         * 用于对话侧的图片能力门禁——纯文本模型收到图片时给可读提示，
         * 而非把图发过去让模型侧报晦涩错误。
         * V2.24.0：降级为兼容别名——运行时判定统一走 capabilities 数组（DB 优先），
         * yml capability 仅作为 DB 无记录时的兜底种子。
         */
        private String capability = "text";

        /**
         * V2.24.0：模型能力数组（DB llm_provider.capabilities 透传；yml 兑底时由 capability 映射）。
         * 取值：text/image/audio/video/tool_call/reasoning
         */
        private java.util.List<String> capabilities;

        /**
         * 模型描述（用于前端展示）
         */
        private String description;

        /** V2.24.0：通用能力判定（大写不敏感） */
        public boolean supports(String cap) {
            if (capabilities != null && !capabilities.isEmpty()) {
                return capabilities.stream().anyMatch(c -> c.equalsIgnoreCase(cap));
            }
            // 兼容回退：老 yml 单值 capability 映射（image 门禁场景）
            return supportsImage();
        }

        /** 是否支持图片输入 */
        public boolean supportsImage() {
            if (capabilities != null && !capabilities.isEmpty()) {
                return supports("image");
            }
            return "multimodal".equalsIgnoreCase(capability);
        }
    }

    /**
 * 清空模型实例缓存池（T3 配置中心：DB 配置变更后由 ModelProviderService 调用，
 * 下次 getChatModel/getStreamingChatModel 时按新配置重建。thinking 压制逻辑在 create 内部，不受影响）
 */
    public void clearFactoryCaches() {
        chatClientCache.clear();
        streamingCache.clear();
    }

    /**
     * V2.13.0 R1/T1：按模型 ID 前缀清理缓存（temperature 覆写实例随配置变更一并重建）。
     */
    public void clearFactoryCachesFor(String modelId) {
        chatClientCache.keySet().removeIf(k -> k.equals(modelId) || k.startsWith(modelId + "_"));
        streamingCache.keySet().removeIf(k -> k.equals(modelId) || k.startsWith(modelId + "_"));
    }

/**
     * 根据模型 ID 获取 ChatModel
     */
    public ChatModel getChatModel(String modelId) {
        return chatClientCache.computeIfAbsent(modelId, this::createChatModel);
    }

    /**
     * 根据模型 ID 获取 StreamingChatModel
     */
    public StreamingChatModel getStreamingChatModel(String modelId) {
        return streamingCache.computeIfAbsent(modelId, this::createStreamingChatModel);
    }

    /**
     * 获取当前激活的 ChatModel
     */
    public ChatModel getActiveChatModel() {
        return getChatModel(activeModel);
    }

    /**
     * 根据模型 ID 获取带 maxTokens 限制的 ChatModel
     * @param modelId 模型 ID
     * @param maxTokens 最大生成 token 数
     */
    public ChatModel getChatModel(String modelId, int maxTokens) {
        return chatClientCache.computeIfAbsent(modelId + "_max" + maxTokens, id -> createChatModel(modelId, maxTokens));
    }

    /**
     * V2.13.0 R1/T1：根据模型 ID 获取带 temperature 覆写的 ChatModel（评测链路用）。
     * 缓存键加 `_t` 后缀（与 _max 前例同模式），不影响同 ID 原温度实例；
     * 配置变更时 clearFactoryCaches 一并清掉（键前缀同 modelId 开头，遍历清理）。
     * @param modelId 模型 ID
     * @param temperature 覆写温度（评测生成确定性用，如 0.0）
     */
    public ChatModel getChatModel(String modelId, double temperature) {
        return chatClientCache.computeIfAbsent(modelId + "_t" + temperature,
                id -> createChatModel(modelId, temperature));
    }

    /**
     * 创建 ChatModel（带自定义 temperature 覆写，其余配置同源）
     */
    private ChatModel createChatModel(String modelId, double temperature) {
        ModelConfig config = models.get(modelId);
        if (config == null) {
            throw new IllegalArgumentException("未知模型 ID: " + modelId);
        }

        return OpenAiChatModel.builder()
                .baseUrl(config.getBaseUrl())
                .apiKey(config.getApiKey())
                .modelName(config.getModelName())
                .temperature(temperature)
                .timeout(Duration.ofSeconds(300))
                .maxRetries(2)
                .maxTokens(config.getMaxTokens() != null ? config.getMaxTokens() : 4096)
                .defaultRequestParameters(thinkingDisabledParams())
                .logRequests(true)
                .logResponses(true)
                .build();
    }

    /**
     * 创建 ChatModel
     * 所有服务商均使用 OpenAI 兼容的 /chat/completions 端点
     */
    private ChatModel createChatModel(String modelId) {
        ModelConfig config = models.get(modelId);
        if (config == null) {
            throw new IllegalArgumentException("未知模型 ID: " + modelId +
                    ", 可用模型：" + models.keySet());
        }

        return OpenAiChatModel.builder()
                .baseUrl(config.getBaseUrl())
                .apiKey(config.getApiKey())
                .modelName(config.getModelName())
                .temperature(config.getTemperature())
                .timeout(Duration.ofSeconds(300))
                .maxRetries(2)
                .maxTokens(config.getMaxTokens() != null ? config.getMaxTokens() : 4096)
                .defaultRequestParameters(thinkingDisabledParams())
                .logRequests(true)
                .logResponses(true)
                .build();
    }

    /**
     * 创建 ChatModel（带自定义 maxTokens）
     */
    private ChatModel createChatModel(String modelId, int maxTokens) {
        ModelConfig config = models.get(modelId);
        if (config == null) {
            throw new IllegalArgumentException("未知模型 ID: " + modelId);
        }

        return OpenAiChatModel.builder()
                .baseUrl(config.getBaseUrl())
                .apiKey(config.getApiKey())
                .modelName(config.getModelName())
                .temperature(config.getTemperature())
                .timeout(Duration.ofSeconds(300))
                .maxRetries(2)
                .maxTokens(maxTokens)
                .defaultRequestParameters(thinkingDisabledParams())
                .logRequests(true)
                .logResponses(true)
                .build();
    }

    /**
     * 火山 doubao-seed 系列是深度思考模型：同步与流式统一关闭 thinking。
     * 深度思考模式下模型倾向自己推算而不发起工具请求（P7 Agent 工具链实测），
     * 且思考内容只走 reasoning_content 字段，langchain4j 拿不到。
     */
    private ChatRequestParameters thinkingDisabledParams() {
        Map<String, Object> custom = new HashMap<>();
        custom.put("thinking", Map.of("type", "disabled"));
        return OpenAiChatRequestParameters.builder()
                .customParameters(custom)
                .build();
    }

    /**
     * 创建 StreamingChatModel
     */
    private StreamingChatModel createStreamingChatModel(String modelId) {
        ModelConfig config = models.get(modelId);
        if (config == null) {
            throw new IllegalArgumentException("未知模型 ID: " + modelId +
                    ", 可用模型：" + models.keySet());
        }

        // 火山 doubao-seed 系列是深度思考模型：思考期间只发 reasoning_content，
        // langchain4j 只回调 content（thinking 内容被丢）→ 前端看起来卡住直到流结束；
        // 用 customParameters 平铺 thinking:{type:disabled} 关闭思考，恢复逐字流式。
        // P7 补充：同步 ChatModel 同样关闭 —— 深度思考模式下模型倾向自算不发工具请求。
        Map<String, Object> custom = new HashMap<>();
        custom.put("thinking", Map.of("type", "disabled"));
        ChatRequestParameters params = OpenAiChatRequestParameters.builder()
                .customParameters(custom)
                .build();

        return OpenAiStreamingChatModel.builder()
                .baseUrl(config.getBaseUrl())
                .apiKey(config.getApiKey())
                .modelName(config.getModelName())
                .temperature(config.getTemperature())
                // V2.13.1：流式链路同样带上 maxTokens——此前缺失导致上游按网关默认接断长回答，
                // 半截内容按 success 落库（DB 仅 795 字的实测根因）。
                .maxTokens(config.getMaxTokens() != null ? config.getMaxTokens() : 4096)
                .timeout(Duration.ofSeconds(300))
                .defaultRequestParameters(params)
                .logRequests(true)
                .logResponses(true)
                .build();
    }

    /**
     * 清除指定模型的缓存
     */
    public void evictChatModel(String modelId) {
        chatClientCache.remove(modelId);
        streamingCache.remove(modelId);
    }

    /**
     * 清除所有缓存
     */
    public void evictAllChatModels() {
        chatClientCache.clear();
        streamingCache.clear();
    }
}
