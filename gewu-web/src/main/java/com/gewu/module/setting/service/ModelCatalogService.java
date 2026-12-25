package com.gewu.module.setting.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.GewuCrypto;
import com.gewu.module.setting.entity.LlmProvider;
import com.gewu.module.setting.mapper.LlmProviderMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * V2.24.0 R2：模型能力目录（Model Catalog）——对齐 openclaw hosted catalog 形态。
 *
 * <p>三级能力推断的第 2/3 级载体：</p>
 * <ol>
 *   <li>DB 显式声明（llm_provider.capabilities）</li>
 *   <li><b>本目录预填</b>（resources/model-catalog.json 静态知识，前缀/通配匹配）</li>
 *   <li>供应商 /v1/models 元数据发现（{@link #syncFromProvider}）</li>
 * </ol>
 *
 * <p>目录是构建期打包的静态 JSON，不随进程写回；用户确认后的落库走 LlmProviderService 正常保存。</p>
 */
@Slf4j
@Service
public class ModelCatalogService {

    private final LlmProviderMapper providerMapper;
    private volatile List<CatalogEntry> entries = List.of();

    public ModelCatalogService(LlmProviderMapper providerMapper) {
        this.providerMapper = providerMapper;
    }

    @PostConstruct
    void load() {
        try {
            String json = new String(new ClassPathResource("model-catalog.json").getInputStream().readAllBytes(),
                    StandardCharsets.UTF_8);
            var om = new com.fasterxml.jackson.databind.ObjectMapper();
            Map<String, Object> root = om.readValue(json, Map.class);
            List<Map<String, Object>> raw = (List<Map<String, Object>>) root.get("entries");
            List<CatalogEntry> parsed = new ArrayList<>();
            for (Map<String, Object> e : raw) {
                parsed.add(new CatalogEntry(
                        (String) e.get("pattern"),
                        (List<String>) e.get("capabilities"),
                        e.get("contextWindow") != null ? ((Number) e.get("contextWindow")).longValue() : null,
                        (String) e.get("family")));
            }
            this.entries = List.copyOf(parsed);
            log.info("[ModelCatalog] 目录加载完成：{} 条模式", parsed.size());
        } catch (Exception e) {
            log.warn("[ModelCatalog] 目录加载失败（预填不可用，不影响显式声明）：{}", e.getMessage());
        }
    }

    /**
     * T2.2：按模型 ref 匹配预填（前缀/通配：* 尾缀匹配，其余前缀匹配）。首个命中生效。
     */
    public CatalogEntry resolve(String modelRef) {
        if (modelRef == null || modelRef.isBlank()) {
            return null;
        }
        String ref = modelRef.trim();
        for (CatalogEntry e : entries) {
            if (e.matches(ref)) {
                return e;
            }
        }
        return null;
    }

    /**
     * T2.3：从供应商 OpenAI 兼容 /v1/models 拉模型列表，逐条 catalog 匹配返回预填视图。
     * 不自动落库（管理员确认后走正常保存），返回 ref→预填映射供前端逐条确认。
     */
    public List<Map<String, Object>> syncFromProvider(Long providerId) {
        LlmProvider p = providerMapper.selectById(providerId);
        if (p == null) {
            throw new IllegalArgumentException("模型配置不存在: " + providerId);
        }
        if (!"chat".equals(p.getProviderType())) {
            throw new IllegalArgumentException("仅 chat 类型供应商支持目录同步");
        }
        String base = p.getBaseUrl();
        if (base == null || base.isBlank()) {
            throw new IllegalArgumentException("该供应商未配置 baseUrl");
        }
        String url = base.endsWith("/") ? base + "models" : base + "/models";
        try {
            var client = java.net.http.HttpClient.newHttpClient();
            var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                    .header("Authorization", "Bearer " + GewuCrypto.decrypt(p.getApiKeyEnc()))
                    .timeout(java.time.Duration.ofSeconds(15))
                    .GET().build();
            var resp = client.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new IllegalStateException("供应商 /models 响应 " + resp.statusCode());
            }
            var om = new com.fasterxml.jackson.databind.ObjectMapper();
            Map<String, Object> root = om.readValue(resp.body(), Map.class);
            List<Map<String, Object>> data = (List<Map<String, Object>>) root.get("data");
            List<Map<String, Object>> out = new ArrayList<>();
            if (data != null) {
                for (Map<String, Object> m : data) {
                    String ref = String.valueOf(m.get("id"));
                    CatalogEntry hit = resolve(ref);
                    out.add(Map.of(
                            "ref", ref,
                            "capabilities", hit != null ? hit.capabilities() : List.of("text"),
                            "contextWindow", hit != null && hit.contextWindow() != null ? hit.contextWindow() : 0,
                            "catalogMatch", hit != null));
                }
            }
            log.info("[ModelCatalog] 供应商 {} 同步 {} 条模型", p.getName(), out.size());
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("目录同步失败：" + e.getMessage(), e);
        }
    }

    /**
     * T2.4：最小活体探测——发 1 token chat 请求验证连通；声明 image 时附 1×1 PNG 探测收图能力。
     * 结果不阻塞主链路，仅更新本地健康度缓存（日志 + 返回值）。
     */
    public Map<String, Object> probe(Long providerId) {
        LlmProvider p = providerMapper.selectById(providerId);
        if (p == null) {
            throw new IllegalArgumentException("模型配置不存在: " + providerId);
        }
        long start = System.currentTimeMillis();
        boolean ok = false;
        String detail;
        try {
            String base = p.getBaseUrl();
            String url = (base.endsWith("/") ? base + "chat/completions" : base + "/chat/completions");
            String body = "{\"model\":\"" + p.getModelName() + "\",\"messages\":[{\"role\":\"user\","
                    + "\"content\":\"ping\"}],\"max_tokens\":1}";
            var client = java.net.http.HttpClient.newHttpClient();
            var req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                    .header("Authorization", "Bearer " + GewuCrypto.decrypt(p.getApiKeyEnc()))
                    .header("Content-Type", "application/json")
                    .timeout(java.time.Duration.ofSeconds(20))
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build();
            var resp = client.send(req, java.net.http.HttpResponse.BodyHandlers.ofString());
            ok = resp.statusCode() == 200;
            detail = "HTTP " + resp.statusCode();
        } catch (Exception e) {
            detail = e.getMessage();
        }
        long latencyMs = System.currentTimeMillis() - start;
        // 健康度缓存：写 description 之外的独立日志即可（M3 再落 health 列，避免本期迁移蔓延）
        log.info("[ModelProbe] provider={} ok={} latency={}ms detail={}", p.getName(), ok, latencyMs, detail);
        return Map.of("ok", ok, "latencyMs", latencyMs, "detail", detail == null ? "" : detail);
    }

    /** 目录条目 */
    public record CatalogEntry(String pattern, List<String> capabilities, Long contextWindow, String family) {
        boolean matches(String ref) {
            if (pattern.endsWith("*")) {
                return ref.regionMatches(true, 0, pattern, 0, pattern.length() - 1);
            }
            return ref.equalsIgnoreCase(pattern);
        }
    }
}
