package com.gewu.module.knowledge.rerank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智谱 rerank Provider
 *
 * <p>POST {baseUrl}/paas/v4/rerank，响应 results[].index / relevance_score。
 * baseUrl 支持 https://open.bigmodel.cn 或 .../api/paas/v4 两种写法。</p>
 */
@Component
public class ZhipuRerankProvider implements RerankProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DEFAULT_MODEL = "rerank";

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1))
            .build();

    @Override
    public String vendor() {
        return "zhipu";
    }

    @Override
    public List<RerankItem> rerank(String query, List<String> documents, RerankCredential credential) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", credential.model() == null || credential.model().isBlank()
                ? DEFAULT_MODEL : credential.model());
        body.put("query", query);
        body.put("documents", documents);
        body.put("top_n", documents.size());

        HttpRequest request = HttpRequest.newBuilder()
                .uri(endpoint(credential.baseUrl()))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + credential.apiKey())
                // LLM 调用入口统一 POST
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("智谱 rerank HTTP " + response.statusCode()
                    + ": " + abbreviate(response.body()));
        }
        return AliyunRerankProvider.parse(MAPPER.readTree(response.body()).path("results"));
    }

    /** baseUrl 兼容带 /api、/api/paas/v4 或裸域名的写法 */
    private URI endpoint(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith("/api/paas/v4") || base.endsWith("/paas/v4")) {
            return URI.create(base + "/rerank");
        }
        if (base.endsWith("/api")) {
            return URI.create(base + "/paas/v4/rerank");
        }
        return URI.create(base + "/paas/v4/rerank");
    }

    private static String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() > 200 ? body.substring(0, 200) : body;
    }
}
