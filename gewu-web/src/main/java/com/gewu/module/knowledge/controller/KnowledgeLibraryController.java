package com.gewu.module.knowledge.controller;

import com.gewu.common.R;
import com.gewu.module.knowledge.entity.KnowledgeLibrary;
import com.gewu.module.knowledge.service.KnowledgeLibraryService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识库实体 Controller（V2.14.0 R3）
 *
 * <p>端点：POST /、GET /list、GET /{id}、PUT /{id}、DELETE /{id}。
 * 与既有 /api/knowledge（文档操作，KnowledgeBaseController）职责分离。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/knowledgeLibrary")
@RequiredArgsConstructor
public class KnowledgeLibraryController {

    private final KnowledgeLibraryService libraryService;

    @Data
    public static class LibrarySaveRequest {
        private String name;
        private String description;
        /** V2.15.0 R2：库级向量模型（llm_provider embedding 行 id）；null = 全局默认/保持原值 */
        private Long embeddingProviderId;
    }

    @PostMapping
    public R<KnowledgeLibrary> create(@RequestBody LibrarySaveRequest req, Authentication auth) {
        try {
            String createdBy = auth != null ? auth.getName() : "system";
            return R.success(libraryService.createLibrary(req.getName(), req.getDescription(), createdBy,
                    req.getEmbeddingProviderId()));
        } catch (IllegalArgumentException e) {
            return R.error(e.getMessage());
        }
    }

    /**
     * V2.15.0 R2/T2.1：可选向量模型候选（llm_provider embedding 行，建库/编辑表单下拉源）。
     * 复用既有 /api/settings/providers（ADMIN）亦可，但建库人可能非管理员——本端点只回
     * id/name/modelName/dimension 掩码字段，不含任何密钥信息。
     */
    @GetMapping("/embedding-providers")
    public R<List<Map<String, Object>>> embeddingProviders() {
        return R.success(libraryService.listEmbeddingProviders());
    }

    @GetMapping("/list")
    public R<List<KnowledgeLibrary>> list() {
        return R.success(libraryService.listLibraries());
    }

    @GetMapping("/{id}")
    public R<Map<String, Object>> detail(@PathVariable String id) {
        KnowledgeLibrary lib = libraryService.getById(id);
        if (lib == null) {
            return R.error("知识库不存在");
        }
        Map<String, Object> data = new HashMap<>();
        data.put("library", lib);
        data.put("documentCount", libraryService.countDocuments(id));
        return R.success(data);
    }

    @PutMapping("/{id}")
    public R<KnowledgeLibrary> update(@PathVariable String id, @RequestBody LibrarySaveRequest req) {
        try {
            return R.success(libraryService.updateLibrary(id, req.getName(), req.getDescription(),
                    req.getEmbeddingProviderId()));
        } catch (IllegalArgumentException e) {
            return R.error(e.getMessage());
        }
    }

    /** V2.15.0 R2：清空库级向量模型绑定（回退全局默认） */
    @PostMapping("/{id}/clear-embedding")
    public R<KnowledgeLibrary> clearEmbedding(@PathVariable String id) {
        try {
            return R.success(libraryService.clearEmbeddingProvider(id));
        } catch (IllegalArgumentException e) {
            return R.error(e.getMessage());
        }
    }

    @DeleteMapping("/{id}")
    public R<Map<String, Object>> delete(@PathVariable String id) {
        try {
            int removed = libraryService.deleteLibrary(id);
            Map<String, Object> data = new HashMap<>();
            data.put("removedDocuments", removed);
            return R.success("知识库已删除（含 " + removed + " 篇文档一并停用）", data);
        } catch (IllegalArgumentException e) {
            return R.error(e.getMessage());
        } catch (IllegalStateException e) {
            // 默认库/评测库保护：语义上等价 403（R 统一返回无状态码分层，错误文案明示）
            return R.error(e.getMessage());
        }
    }
}
