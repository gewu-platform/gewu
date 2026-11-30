package com.gewu.module.knowledge.rerank;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.common.GewuCrypto;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.setting.entity.LlmProvider;
import com.gewu.module.setting.mapper.LlmProviderMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * V2.9.0 R1 T1.3：Rerank 精排服务
 *
 * <p>凭据来自 llm_provider 表（vendor=aliyun/zhipu，优先 provider_type=rerank 且激活的行），
 * 由各 Provider 以 POST 调用供应商接口；开关默认关闭，不可达/超时（3s）一律降级返回 RRF 原序，
 * 不阻断检索链路。</p>
 */
@Slf4j
@Service
public class RerankService {

    private final LlmProviderMapper providerMapper;
    private final List<RerankProvider> providers;

    /** 默认 false：上线先走 RRF 原序，验证供应商可用后再开启 */
    @Value("${gewu.knowledge.rerank.enabled:false}")
    private volatile boolean enabled;

    public RerankService(LlmProviderMapper providerMapper, List<RerankProvider> providers) {
        this.providerMapper = providerMapper;
        this.providers = providers == null ? List.of() : providers;
    }

    /**
     * 对融合结果精排，返回至多 topN 条；任何异常均降级为输入原序。
     */
    public List<KnowledgeSearchResult> rerank(String query, List<KnowledgeSearchResult> chunks, int topN) {
        int limit = chunks == null ? 0 : (topN > 0 ? Math.min(topN, chunks.size()) : chunks.size());
        if (!enabled || limit == 0) {
            return truncate(chunks, limit);
        }

        long start = System.nanoTime();
        try {
            RerankRoute route = resolveRoute();
            if (route == null) {
                log.warn("[R1] rerank 降级：llm_provider 中无可用 aliyun/zhipu 配置，elapsedMs={}", elapsedMs(start));
                return truncate(chunks, limit);
            }

            List<String> documents = chunks.stream()
                    .map(KnowledgeSearchResult::getContent)
                    .map(text -> text == null ? "" : text)
                    .toList();
            List<RerankProvider.RerankItem> items = route.provider().rerank(query, documents, route.credential());
            if (items == null || items.isEmpty()) {
                log.warn("[R1] rerank 降级：{} 返回空结果，elapsedMs={}", route.provider().vendor(), elapsedMs(start));
                return truncate(chunks, limit);
            }

            List<KnowledgeSearchResult> ordered = apply(items, chunks, limit);
            log.info("[R1] rerank 完成：provider={}, input={}, output={}, elapsedMs={}",
                    route.provider().vendor(), chunks.size(), ordered.size(), elapsedMs(start));
            return ordered;
        } catch (Exception e) {
            // 超时/网络异常/凭据异常/响应异常统一降级，保证 RRF 原序可用
            log.warn("[R1] rerank 失败，降级 RRF 原序：{}，elapsedMs={}", e.getMessage(), elapsedMs(start));
            return truncate(chunks, limit);
        }
    }

    /** 供单测显式开启开关（生产由 @Value 注入） */
    void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /** 从 llm_provider 取凭据并按 vendor 选 Provider */
    private RerankRoute resolveRoute() {
        List<LlmProvider> rows = providerMapper.selectList(new LambdaQueryWrapper<LlmProvider>()
                .in(LlmProvider::getVendor, "aliyun", "zhipu")
                .orderByDesc(LlmProvider::getIsActive)
                .orderByAsc(LlmProvider::getId));
        if (rows == null || rows.isEmpty()) {
            return null;
        }
        LlmProvider row = rows.stream()
                .filter(p -> "rerank".equalsIgnoreCase(p.getProviderType()))
                .findFirst()
                .orElse(rows.get(0));
        RerankProvider provider = providers.stream()
                .filter(p -> row.getVendor() != null && row.getVendor().equalsIgnoreCase(p.vendor()))
                .findFirst()
                .orElse(null);
        if (provider == null || row.getBaseUrl() == null || row.getBaseUrl().isBlank()) {
            return null;
        }
        String storedKey = row.getApiKeyEnc();
        if (storedKey == null || storedKey.isBlank()) {
            throw new IllegalStateException("rerank 配置 [" + row.getName() + "] 缺少 API Key");
        }
        String apiKey = GewuCrypto.isEncrypted(storedKey) ? GewuCrypto.decrypt(storedKey) : storedKey;
        String model = row.getModelName() == null || row.getModelName().isBlank() ? null : row.getModelName();
        return new RerankRoute(provider, new RerankProvider.RerankCredential(row.getBaseUrl(), apiKey, model));
    }

    /** 按供应商返回的 (index, score) 重排；未覆盖的条目按原序补齐 */
    private List<KnowledgeSearchResult> apply(List<RerankProvider.RerankItem> items,
                                             List<KnowledgeSearchResult> chunks, int limit) {
        List<RerankProvider.RerankItem> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparingDouble(RerankProvider.RerankItem::score).reversed());

        List<KnowledgeSearchResult> ordered = new ArrayList<>(Math.min(limit, chunks.size()));
        Set<Integer> used = new HashSet<>();
        for (RerankProvider.RerankItem item : sorted) {
            int index = item.index();
            if (index < 0 || index >= chunks.size() || !used.add(index) || ordered.size() >= limit) {
                continue;
            }
            KnowledgeSearchResult copy = copyOf(chunks.get(index));
            copy.setRerankScore(item.score());
            ordered.add(copy);
        }
        for (int i = 0; i < chunks.size() && ordered.size() < limit; i++) {
            if (!used.contains(i)) {
                ordered.add(copyOf(chunks.get(i)));
            }
        }
        return ordered;
    }

    private List<KnowledgeSearchResult> truncate(List<KnowledgeSearchResult> chunks, int limit) {
        if (chunks == null || limit <= 0) {
            return List.of();
        }
        List<KnowledgeSearchResult> result = new ArrayList<>(Math.min(limit, chunks.size()));
        for (int i = 0; i < Math.min(limit, chunks.size()); i++) {
            result.add(copyOf(chunks.get(i)));
        }
        return result;
    }

    private KnowledgeSearchResult copyOf(KnowledgeSearchResult source) {
        KnowledgeSearchResult copy = new KnowledgeSearchResult();
        copy.setChunkId(source.getChunkId());
        copy.setDocumentId(source.getDocumentId());
        copy.setDocumentName(source.getDocumentName());
        copy.setContent(source.getContent());
        copy.setChunkIndex(source.getChunkIndex());
        copy.setSimilarity(source.getSimilarity());
        copy.setRerankScore(source.getRerankScore());
        return copy;
    }

    private long elapsedMs(long startNano) {
        return (System.nanoTime() - startNano) / 1_000_000;
    }

    private record RerankRoute(RerankProvider provider, RerankProvider.RerankCredential credential) {
    }
}
