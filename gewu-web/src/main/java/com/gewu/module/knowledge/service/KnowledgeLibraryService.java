package com.gewu.module.knowledge.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.entity.KnowledgeLibrary;
import com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper;
import com.gewu.module.knowledge.mapper.KnowledgeLibraryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 知识库实体业务服务（V2.14.0 R3：库生命周期）。
 *
 * <p>与 {@link KnowledgeBaseService}（文档/检索）职责分离：本类只管库 CRUD 与
 * 级联软删。删除语义 = 级联软删（库 + 库内全部文档标记 deleted=1，MinIO 物理文件
 * 不动，与既有单文档删除同一范式）；{@code is_default} 行与评测库删除拒绝。</p>
 *
 * <p>V2.15.0 R2：建库/编辑透出 {@code embeddingProviderId}（库级向量模型绑定）——
 * 可空 = 全局默认；传入时校验目标供应商存在且 provider_type=embedding。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeLibraryService extends ServiceImpl<KnowledgeLibraryMapper, KnowledgeLibrary> {

    /** 评测库固定业务键（V2.14.0 R4：评测资产，删除保护与默认库同待遇） */
    public static final String EVALS_LIBRARY_ID = "evals";

    private final KnowledgeDocumentMapper documentMapper;
    /** V2.17.2/A6：删库级联复用单文档删除语义（清 chunk/向量/MinIO 对象）；对方无反向依赖，无循环 */
    private final KnowledgeBaseService knowledgeBaseService;
    /** V2.15.0 R2/T4.1：供应商行校验（llm_provider，embeddingProviderId 有效性校验） */
    private final com.gewu.module.setting.mapper.LlmProviderMapper providerMapper;

    public List<KnowledgeLibrary> listLibraries() {
        return this.list(new LambdaQueryWrapper<KnowledgeLibrary>()
                .orderByDesc(KnowledgeLibrary::getIsDefault)
                .orderByAsc(KnowledgeLibrary::getCreateTime));
    }

    @Transactional
    public KnowledgeLibrary createLibrary(String name, String description, String createdBy) {
        return createLibrary(name, description, createdBy, null);
    }

    /**
     * V2.15.0 R2/T2.1：建库支持库级向量模型绑定。embeddingProviderId 可空 = 全局默认；
     * 非空时校验目标供应商存在且 provider_type=embedding（T2.1 候选来源 = llm_provider embedding 行）。
     */
    @Transactional
    public KnowledgeLibrary createLibrary(String name, String description, String createdBy,
                                          Long embeddingProviderId) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("库名称不能为空");
        }
        long dup = this.count(new LambdaQueryWrapper<KnowledgeLibrary>()
                .eq(KnowledgeLibrary::getName, name.trim()));
        if (dup > 0) {
            throw new IllegalArgumentException("库名称已存在: " + name.trim());
        }
        KnowledgeLibrary lib = new KnowledgeLibrary();
        lib.setId(UUID.randomUUID().toString());
        lib.setName(name.trim());
        lib.setDescription(description);
        lib.setIsDefault(0);
        lib.setEmbeddingProviderId(resolveEmbeddingProviderId(embeddingProviderId));
        lib.setCreatedBy(createdBy != null ? createdBy : "system");
        lib.setCreateTime(LocalDateTime.now());
        lib.setUpdateTime(LocalDateTime.now());
        this.save(lib);
        log.info("[V2.14.0] 知识库已创建: id={} name={} createdBy={} embeddingProviderId={}",
                lib.getId(), lib.getName(), lib.getCreatedBy(), lib.getEmbeddingProviderId());
        return lib;
    }

    @Transactional
    public KnowledgeLibrary updateLibrary(String id, String name, String description) {
        return updateLibrary(id, name, description, null);
    }

    /**
     * V2.15.0 R2/T2.1：编辑支持换绑库级向量模型。embeddingProviderId 传 null = 保持原值
     * （部分更新语义，与 name/description 一致）；显式清绑走 DELETE 语义不在本端点
     * （换绑后存量向量维度可能失配，检索按 model_id 行级共存——见 PLAN T2.4 降级承诺）。
     */
    @Transactional
    public KnowledgeLibrary updateLibrary(String id, String name, String description,
                                          Long embeddingProviderId) {
        KnowledgeLibrary lib = this.getById(id);
        if (lib == null) {
            throw new IllegalArgumentException("知识库不存在: " + id);
        }
        // 定向更新（阿里规范：避免全字段回写覆盖并发修改的其他列）
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<KnowledgeLibrary> uw =
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<KnowledgeLibrary>()
                        .eq(KnowledgeLibrary::getId, id);
        if (name != null && !name.isBlank()) {
            long dup = this.count(new LambdaQueryWrapper<KnowledgeLibrary>()
                    .eq(KnowledgeLibrary::getName, name.trim())
                    .ne(KnowledgeLibrary::getId, id));
            if (dup > 0) {
                throw new IllegalArgumentException("库名称已存在: " + name.trim());
            }
            uw.set(KnowledgeLibrary::getName, name.trim());
            lib.setName(name.trim());
        }
        if (description != null) {
            uw.set(KnowledgeLibrary::getDescription, description);
            lib.setDescription(description);
        }
        if (embeddingProviderId != null) {
            Long resolved = resolveEmbeddingProviderId(embeddingProviderId);
            uw.set(KnowledgeLibrary::getEmbeddingProviderId, resolved);
            lib.setEmbeddingProviderId(resolved);
        }
        uw.set(KnowledgeLibrary::getUpdateTime, LocalDateTime.now());
        this.update(uw);
        return lib;
    }

    /**
     * V2.15.0 R2：清空库级向量模型绑定（回退全局默认）。
     * 用 LambdaUpdateWrapper 显式 set null（MyBatis-Plus updateById 默认忽略 null 字段）。
     */
    @Transactional
    public KnowledgeLibrary clearEmbeddingProvider(String id) {
        KnowledgeLibrary lib = this.getById(id);
        if (lib == null) {
            throw new IllegalArgumentException("知识库不存在: " + id);
        }
        this.update(new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<KnowledgeLibrary>()
                .eq(KnowledgeLibrary::getId, id)
                .set(KnowledgeLibrary::getEmbeddingProviderId, null)
                .set(KnowledgeLibrary::getUpdateTime, LocalDateTime.now()));
        lib.setEmbeddingProviderId(null);
        log.info("[V2.15.0] 库级向量模型绑定已清空（回退全局默认）: id={}", id);
        return lib;
    }

    /**
     * V2.15.0 R2/T2.1：可选向量模型候选（llm_provider embedding 行，建库/编辑表单下拉源）。
     * 只回 id/name/modelName/dimension/isActive，不含任何密钥信息。
     */
    public List<Map<String, Object>> listEmbeddingProviders() {
        // V2.17.2/B7：仅返回激活供应商（停用项不应再被选为新库的向量模型）
        return providerMapper.selectList(new LambdaQueryWrapper<com.gewu.module.setting.entity.LlmProvider>()
                        .eq(com.gewu.module.setting.entity.LlmProvider::getProviderType, "embedding")
                        .eq(com.gewu.module.setting.entity.LlmProvider::getIsActive, true)
                        .orderByAsc(com.gewu.module.setting.entity.LlmProvider::getId))
                .stream().map(p -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("id", p.getId());
                    m.put("name", p.getName());
                    m.put("modelName", p.getModelName());
                    m.put("dimension", p.getDimension());
                    m.put("isActive", p.getIsActive());
                    return m;
                }).toList();
    }

    /**
     * V2.15.0 R2：供应商绑定值解析——null 原样返回（= 全局默认）；
     * 非空校验存在且 provider_type=embedding（T4.1 前置拦截，防绑定悬空）。
     */
    private Long resolveEmbeddingProviderId(Long embeddingProviderId) {
        if (embeddingProviderId == null) {
            return null;
        }
        var provider = providerMapper.selectById(embeddingProviderId);
        if (provider == null || !"embedding".equals(provider.getProviderType())) {
            throw new IllegalArgumentException("向量模型不存在或类型不符: id=" + embeddingProviderId);
        }
        return embeddingProviderId;
    }

    /**
     * 级联软删：库 + 库内全部未删除文档标记 deleted=1（chunk 行与 MinIO 对象不动，
     * 与既有单文档删除语义一致——chunk 表 document_id 外键 ON DELETE CASCADE 仅在
     * 物理删除时触发，软删不触及）。
     *
     * @return 本次一并停用的文档数
     */
    @Transactional
    public int deleteLibrary(String id) {
        KnowledgeLibrary lib = this.getById(id);
        if (lib == null) {
            throw new IllegalArgumentException("知识库不存在: " + id);
        }
        if (lib.getIsDefault() != null && lib.getIsDefault() == 1) {
            throw new com.gewu.common.BizException(403, "默认知识库不允许删除");
        }
        if (EVALS_LIBRARY_ID.equals(id)) {
            throw new com.gewu.common.BizException(403, "评测知识库不允许删除（评测资产保护）");
        }
        List<KnowledgeDocument> docs = documentMapper.selectList(new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getKbId, id)
                .eq(KnowledgeDocument::getDeleted, 0));
        // V2.17.2/A6：级联软删补全——chunk/向量/MinIO 对象同步清理（原先只标文档 deleted=1，
        // 残留 chunk 与向量占存储且库删后永远不可达）。复用单文档删除语义（物理清 chunk/向量 + 软删文档 + 删对象）。
        for (KnowledgeDocument doc : docs) {
            try {
                knowledgeBaseService.deleteDocument(doc.getId());
            } catch (Exception e) {
                // 单文档清理失败不阻断删库（可观测：日志留 key，人工可补删）
                log.warn("[A6] 删库时文档清理失败（继续）：docId={}, err={}", doc.getId(), e.getMessage());
            }
        }
        this.removeById(id);
        log.info("[V2.14.0] 知识库已级联软删: id={} name={} documents={}", id, lib.getName(), docs.size());
        return docs.size();
    }

    /** 库内文档数（未删除；库详情页/删除确认提示用） */
    public long countDocuments(String id) {
        return documentMapper.selectCount(new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getKbId, id)
                .eq(KnowledgeDocument::getDeleted, 0));
    }
}
