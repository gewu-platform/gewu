package com.gewu.module.knowledge.controller;

import com.gewu.common.R;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.service.ChunkTokenReindexService;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库 Controller
 *
 * 端点：upload / documents / document/{id} GET+DELETE / search / reindex-tokens
 * 需认证（SecurityConfig anyRequest().authenticated()）；reindex-tokens 仅 ROLE_ADMIN
 */
@Slf4j
@RestController
@RequestMapping("/api/knowledge")
@RequiredArgsConstructor
public class KnowledgeBaseController {

    private final KnowledgeBaseService knowledgeBaseService;
    private final ChunkTokenReindexService chunkTokenReindexService;
    /** V2.15.0 R4：库级重嵌入（换模型）后台服务 */
    private final com.gewu.module.knowledge.service.LibraryReEmbeddingService reEmbeddingService;
    /** P0/sec-08：归属校验依赖的权限工具 */
    private final com.gewu.module.monitor.service.UsageQuotaService usageQuotaService;
    private final com.gewu.module.knowledge.service.KnowledgeLibraryService libraryService;

    /**
     * V2.18.0/F-1.2：引用原文回查（getQuote 对标）——按 chunkId 取完整原文片段 + 所属文档信息。
     * 证据面板点开看原文（evidence 里已有 chunkId），只读端点（认证即可，同检索语义）。
     */
    @GetMapping("/quote/{chunkId}")
    public R<java.util.Map<String, Object>> quote(@PathVariable Long chunkId) {
        var chunk = knowledgeBaseService.getChunk(chunkId);
        if (chunk == null) {
            throw new com.gewu.common.BizException(404, "引用片段不存在: " + chunkId);
        }
        var doc = knowledgeBaseService.getDocumentById(chunk.getDocumentId());
        java.util.Map<String, Object> r = new java.util.LinkedHashMap<>();
        r.put("chunkId", chunk.getId());
        r.put("documentId", chunk.getDocumentId());
        r.put("docName", doc != null ? doc.getFileName() : null);
        r.put("chunkIndex", chunk.getChunkIndex());
        r.put("content", chunk.getContent());
        return R.success(r);
    }

    @PostMapping("/upload")
    public R<KnowledgeDocument> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "kbId", required = false) String kbId,
            Authentication auth) throws Exception {
        if (file.isEmpty()) {
            return R.error("请选择要上传的文件");
        }
        String createdBy = auth != null ? auth.getName() : "system";
        // P0/sec-08：指定目标库时校验归属（owner 或 admin 才能向库中写入文档）
        if (kbId != null && !kbId.isBlank()) {
            ensureLibraryWritable(kbId);
        }
        log.info("User {} uploading document: {} (kbId={})", createdBy, file.getOriginalFilename(), kbId);
        KnowledgeDocument doc = knowledgeBaseService.saveDocument(file, createdBy, kbId);
        return R.success("上传成功，解析进行中", doc);
    }

    /**
     * P0/sec-08：删除文档前校验归属——文档创建人或 ADMIN（对齐 ensureAccessible 语义）
     */
    @DeleteMapping("/document/{id}")
    public R<Void> deleteDocument(@PathVariable Long id) {
        KnowledgeDocument doc = knowledgeBaseService.getDocumentDetail(id);
        if (doc == null) {
            return R.error("文档不存在");
        }
        if (!usageQuotaService.isCurrentUserAdmin()
                && (doc.getCreatedBy() == null || !doc.getCreatedBy().equals(currentUsername()))) {
            throw new com.gewu.common.BizException(403, "仅文档创建人或管理员可删除该文档");
        }
        boolean ok = knowledgeBaseService.deleteDocument(id);
        if (!ok) {
            return R.error("删除失败");
        }
        return R.success();
    }

    /** P0/sec-08：向指定库写入前校验——库创建人或 ADMIN */
    private void ensureLibraryWritable(String kbId) {
        if (usageQuotaService.isCurrentUserAdmin()) {
            return;
        }
        com.gewu.module.knowledge.entity.KnowledgeLibrary lib = libraryService.getById(kbId);
        if (lib == null) {
            throw new com.gewu.common.BizException(404, "知识库不存在: " + kbId);
        }
        if (lib.getCreatedBy() == null || !lib.getCreatedBy().equals(currentUsername())) {
            throw new com.gewu.common.BizException(403, "仅知识库创建人或管理员可向该库上传文档");
        }
    }

    /** P0/sec-08：当前认证用户名（未认证返回 null，交给 admin 判定兜底拒绝） */
    private String currentUsername() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder
                        .getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getName())) {
            return null;
        }
        return auth.getName();
    }

    /**
     * V2.14.0 R1：kbId 可选过滤（空 = 全库文档，管理视图兼容）。
     */
    @GetMapping("/documents")
    public R<List<KnowledgeDocument>> listDocuments(
            @RequestParam(value = "kbId", required = false) String kbId) {
        return R.success(knowledgeBaseService.listDocumentsByLibrary(kbId));
    }

    @GetMapping("/document/{id}")
    public R<KnowledgeDocument> getDocument(@PathVariable Long id) {
        KnowledgeDocument doc = knowledgeBaseService.getDocumentDetail(id);
        if (doc == null) {
            return R.error("文档不存在");
        }
        return R.success(doc);
    }

    /**
     * V2.10.0 R2：历史 chunk content_tokens 后台重索引（仅 ROLE_ADMIN）。
     *
     * <p>对 content_tokens IS NULL 的 document_chunk 用 jieba 补分词回填，
     * 异步分批（每 200 条）执行，接口立即返回；不重复索引已有 tokens 的行。</p>
     */
    @PreAuthorize("hasAuthority('knowledge:ops')")
    @PostMapping("/reindex-tokens")
    public R<Map<String, Object>> reindexTokens() {
        boolean alreadyRunning = chunkTokenReindexService.isRunning();
        if (!alreadyRunning) {
            chunkTokenReindexService.reindexAsync();
        }
        Map<String, Object> data = new HashMap<>();
        data.put("pending", chunkTokenReindexService.countPending());
        data.put("alreadyRunning", alreadyRunning);
        log.info("reindex-tokens triggered: alreadyRunning={}, pending={}",
                alreadyRunning, data.get("pending"));
        return R.success(alreadyRunning ? "重索引任务已在运行中，请稍后" : "重索引任务已启动", data);
    }

    /**
     * V2.15.0 R4/T2.4：库切换向量模型 → 触发整库重嵌入（仅 ROLE_ADMIN）。
     *
     * <p>前置校验（T4.3）：维度失配拦截 + 模型有效性；库未绑定库级模型时拒绝
     * （全局默认模型切换走既有文档化方案）。承诺口径：非原子切换、进度可查——
     * 重嵌入期间旧模型向量照常可检索（model_id 行级共存）。</p>
     *
     * <p>targetModelId 规范与向量行 model_id 一致：provider:{id}（库级绑定）。</p>
     */
    @PreAuthorize("hasAuthority('knowledge:ops')")
    @PostMapping("/libraries/{kbId}/reembed")
    public R<Map<String, Object>> reembedLibrary(@PathVariable String kbId) {
        com.gewu.module.knowledge.entity.KnowledgeLibrary lib =
                reEmbeddingService.getLibrary(kbId);
        if (lib == null) {
            return R.error("知识库不存在: " + kbId);
        }
        if (lib.getEmbeddingProviderId() == null) {
            return R.error("该库未绑定库级向量模型，重嵌入不适用（全局默认模型切换见 docs/V1.0-PLAN.md 文档化方案）");
        }
        String targetModelId = "provider:" + lib.getEmbeddingProviderId();
        String violation = reEmbeddingService.precheckDimensionMismatch(kbId);
        if (violation != null) {
            return R.error(violation);
        }
        boolean alreadyRunning = reEmbeddingService.isRunning();
        if (!alreadyRunning) {
            reEmbeddingService.reEmbedLibraryAsync(kbId, targetModelId);
        }
        Map<String, Object> data = new HashMap<>();
        data.put("alreadyRunning", alreadyRunning);
        data.put("targetModelId", targetModelId);
        data.put("progress", reEmbeddingService.progress(kbId));
        log.info("reembed triggered: kbId={} targetModelId={} alreadyRunning={}",
                kbId, targetModelId, alreadyRunning);
        return R.success(alreadyRunning ? "重嵌入任务已在运行中，请稍后" : "整库重嵌入任务已启动", data);
    }

    /**
     * V2.15.0 R4/T2.4：重嵌入进度查询（各模型向量行数，进度可查承诺的观测面）。
     */
    @PreAuthorize("hasAuthority('knowledge:ops')")
    @GetMapping("/libraries/{kbId}/reembed/progress")
    public R<List<Map<String, Object>>> reembedProgress(@PathVariable String kbId) {
        return R.success(reEmbeddingService.progress(kbId));
    }

    @GetMapping("/search")
    public R<List<KnowledgeSearchResult>> search(
            @RequestParam String query,
            @RequestParam(defaultValue = "5") int topK,
            @RequestParam(value = "kbId", required = false) String kbId) {
        if (query.isBlank()) {
            return R.error("搜索关键词不能为空");
        }
        // V2.14.0 R1：kbId 可选（缺省 = 默认库，向后兼容；不再支持全库检索语义）
        String effectiveKbId = (kbId != null && !kbId.isBlank())
                ? kbId.trim() : KnowledgeBaseService.DEFAULT_KNOWLEDGE_BASE_ID;
        List<KnowledgeSearchResult> results =
                knowledgeBaseService.hybridSearchInLibraries(query, List.of(effectiveKbId), topK, null);
        log.info("Search '{}' kbId={} returned {} results", query, effectiveKbId, results.size());
        return R.success(results);
    }
}
