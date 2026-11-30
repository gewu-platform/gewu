package com.gewu.module.knowledge.rerank;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Duration;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 阿里百炼 rerank Provider（gte-rerank）
 *
 * <p>POST {baseUrl}/api/v1/services/rerank/text-rerank/text-rerank，
 * 响应 output.results[].index / relevance_score。</p>
 */
@Component
public class AliyunRerankProvider implements RerankProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DEFAULT_MODEL = "gte-rerank";
    private static final String API_V1 = "/api/v1";
    private static final String RERANK_PATH = "/services/rerank/text-rerank/text-rerank";

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(1))
            .build();

    @Override
    public String vendor() {
        return "aliyun";
    }

    @Override
    public List<RerankItem> rerank(String query, List<String> documents, RerankCredential credential) throws Exception {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("query", query);
        input.put("documents", documents);
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("return_documents", false);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", credential.model() == null || credential.model().isBlank()
                ? DEFAULT_MODEL : credential.model());
        body.put("input", input);
        body.put("parameters", parameters);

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
            throw new IllegalStateException("百炼 rerank HTTP " + response.statusCode()
                    + ": " + abbreviate(response.body()));
        }
        JsonNode results = MAPPER.readTree(response.body()).path("output").path("results");
        return parse(results);
    }

    /** baseUrl 可带或不带 /api/v1，统一拼出完整端点 */
    private URI endpoint(String baseUrl) {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (base.endsWith(API_V1)) {
            base = base.substring(0, base.length() - API_V1.length());
        }
        return URI.create(base + API_V1 + RERANK_PATH);
    }

    /** 兼容两种字段命名：relevance_score / score */
    static List<RerankItem> parse(JsonNode results) {
        List<RerankItem> items = new ArrayList<>();
        if (!results.isArray()) {
            return items;
        }
        for (JsonNode node : results) {
            int index = node.path("index").asInt(-1);
            JsonNode scoreNode = node.has("relevance_score") ? node.path("relevance_score") : node.path("score");
            double score = scoreNode.isNumber() ? scoreNode.asDouble() : 0.0;
            if (index >= 0) {
                items.add(new RerankItem(index, score));
            }
        }
        return items;
    }

    private static String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() > 200 ? body.substring(0, 200) : body;
    }
}
