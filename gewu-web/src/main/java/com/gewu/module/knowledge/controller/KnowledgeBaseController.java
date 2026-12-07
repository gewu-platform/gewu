package com.gewu.module.knowledge.controller;

import com.gewu.common.R;
import com.gewu.module.knowledge.dto.KnowledgeSearchResult;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.service.ChunkTokenReindexService;
import com.gewu.module.knowledge.service.KnowledgeBaseService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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

    @PostMapping("/upload")
    public R<KnowledgeDocument> upload(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "kbId", required = false) String kbId,
            Authentication auth) throws Exception {
        if (file.isEmpty()) {
            return R.error("请选择要上传的文件");
        }
        String createdBy = auth != null ? auth.getName() : "system";
        log.info("User {} uploading document: {} (kbId={})", createdBy, file.getOriginalFilename(), kbId);
        KnowledgeDocument doc = knowledgeBaseService.saveDocument(file, createdBy, kbId);
        return R.success("上传成功，解析进行中", doc);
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

    @DeleteMapping("/document/{id}")
    public R<Void> deleteDocument(@PathVariable Long id) {
        boolean ok = knowledgeBaseService.deleteDocument(id);
        if (!ok) {
            return R.error("删除失败");
        }
        return R.success();
    }

    /**
     * V2.10.0 R2：历史 chunk content_tokens 后台重索引（仅 ROLE_ADMIN）。
     *
     * <p>对 content_tokens IS NULL 的 document_chunk 用 jieba 补分词回填，
     * 异步分批（每 200 条）执行，接口立即返回；不重复索引已有 tokens 的行。</p>
     */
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
