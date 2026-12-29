package com.gewu.module.knowledge.controller;

import com.gewu.common.R;
import com.gewu.module.knowledge.entity.KnowledgeLibrary;
import com.gewu.module.knowledge.service.KnowledgeLibraryService;
import com.gewu.module.knowledge.service.KnowledgeLibraryAclService;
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
    /** P0/sec-08：归属校验依赖的权限工具 */
    private final com.gewu.module.monitor.service.UsageQuotaService usageQuotaService;
    // V3.0.0 R3.6：库级 ACL
    private final KnowledgeLibraryAclService aclService;

    /**
     * P0/sec-08：库更新仅创建人或 ADMIN
     */
    @PutMapping("/{id}")
    public R<KnowledgeLibrary> update(@PathVariable String id, @RequestBody LibrarySaveRequest req) {
        ensureLibraryOwner(id);
        try {
            return R.success(libraryService.updateLibrary(id, req.getName(), req.getDescription(),
                    req.getEmbeddingProviderId()));
        } catch (IllegalArgumentException e) {
            return R.error(e.getMessage());
        }
    }

    /** P0/sec-08：清空库级向量模型绑定仅创建人或 ADMIN */
    @PostMapping("/{id}/clear-embedding")
    public R<KnowledgeLibrary> clearEmbedding(@PathVariable String id) {
        ensureLibraryOwner(id);
        try {
            return R.success(libraryService.clearEmbeddingProvider(id));
        } catch (IllegalArgumentException e) {
            return R.error(e.getMessage());
        }
    }

    /**
     * P0/sec-08：删库仅创建人或 ADMIN（默认库/评测库保护在 service 层保持不变）
     */
    @DeleteMapping("/{id}")
    public R<Map<String, Object>> delete(@PathVariable String id) {
        ensureLibraryOwner(id);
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

    /** P0/sec-08：库归属闸门——创建人或 ADMIN（seed 固定库 createdBy 可能为 system，仅 ADMIN 可改） */
    private void ensureLibraryOwner(String id) {
        if (usageQuotaService.isCurrentUserAdmin()) {
            return;
        }
        KnowledgeLibrary lib = libraryService.getById(id);
        if (lib == null) {
            throw new com.gewu.common.BizException(404, "知识库不存在: " + id);
        }
        String current = currentUsername();
        if (lib.getCreatedBy() == null || current == null || !lib.getCreatedBy().equals(current)) {
            throw new com.gewu.common.BizException(403, "仅知识库创建人或管理员可执行此操作");
        }
    }

    private String currentUsername() {
        Authentication auth = org.springframework.security.core.context.SecurityContextHolder
                .getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getName())) {
            return null;
        }
        return auth.getName();
    }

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
        // V3.0.0 R3.6：库级 ACL——按可见性过滤（管理员/租户管理员全量，其余按 all/creator/shared）
        boolean manager = usageQuotaService.isCurrentUserAdmin();
        String username = currentUsername();
        var visible = aclService.visibleLibraryIds(username, manager);
        var all = libraryService.listLibraries();
        var filtered = visible == null ? all
                : all.stream().filter(lib -> visible.contains(lib.getId())).toList();
        return R.success(filtered);
    }

    /** V3.0.0 R3.6：设置库可见性（创建人或管理员） */
    @PutMapping("/{id}/visibility")
    public R<Void> setVisibility(@PathVariable String id, @RequestBody Map<String, String> body) {
        aclService.setVisibility(id, body.get("visibility"), currentUsername(),
                usageQuotaService.isCurrentUserAdmin());
        return R.success(null);
    }

    /** V3.0.0 R3.6：显式共享/取消共享（创建人或管理员） */
    @PostMapping("/{id}/share")
    public R<Void> share(@PathVariable String id, @RequestBody Map<String, Object> body) {
        Long targetUserId = body.get("userId") != null ? Long.valueOf(String.valueOf(body.get("userId"))) : null;
        boolean revoke = Boolean.parseBoolean(String.valueOf(body.getOrDefault("revoke", "false")));
        if (targetUserId == null) {
            throw new com.gewu.common.BizException(400, "userId 必填");
        }
        aclService.share(id, targetUserId, revoke, currentUsername(),
                usageQuotaService.isCurrentUserAdmin());
        return R.success(null);
    }

    /** V3.0.0 R3.6：共享清单（管理视图） */
    @GetMapping("/{id}/share")
    public R<List<com.gewu.module.knowledge.entity.KnowledgeLibraryShare>> shares(@PathVariable String id) {
        return R.success(aclService.shares(id));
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
}
