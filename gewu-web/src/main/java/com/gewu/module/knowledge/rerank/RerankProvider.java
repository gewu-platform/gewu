package com.gewu.module.knowledge.rerank;

import java.time.Duration;
import java.util.List;

/**
 * V2.9.0 R1 T1.3：Rerank Provider 统一抽象
 *
 * <p>各供应商只负责「构造 POST 请求 + 解析返回的 index/score」，
 * 排序、截断、降级统一由 {@link RerankService} 处理。</p>
 */
public interface RerankProvider {

    /** 单次 rerank 超时（含供应商侧响应），超时即降级 RRF 原序 */
    Duration TIMEOUT = Duration.ofSeconds(3);

    /** 供应商标识，对应 llm_provider.vendor（aliyun / zhipu） */
    String vendor();

    /**
     * 调用供应商 rerank 接口（必须 POST）。
     *
     * @return 按相关性降序的 (文档下标, 相关性分数) 列表
     */
    List<RerankItem> rerank(String query, List<String> documents, RerankCredential credential) throws Exception;

    /** 供应商凭据（由 llm_provider 行解密后构造） */
    record RerankCredential(String baseUrl, String apiKey, String model) {
    }

    /** 供应商返回的单条打分结果 */
    record RerankItem(int index, double score) {
    }
}
