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
import java.util.List;
import java.util.UUID;

/**
 * 知识库实体业务服务（V2.14.0 R3：库生命周期）。
 *
 * <p>与 {@link KnowledgeBaseService}（文档/检索）职责分离：本类只管库 CRUD 与
 * 级联软删。删除语义 = 级联软删（库 + 库内全部文档标记 deleted=1，MinIO 物理文件
 * 不动，与既有单文档删除同一范式）；{@code is_default} 行与评测库删除拒绝。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeLibraryService extends ServiceImpl<KnowledgeLibraryMapper, KnowledgeLibrary> {

    /** 评测库固定业务键（V2.14.0 R4：评测资产，删除保护与默认库同待遇） */
    public static final String EVALS_LIBRARY_ID = "evals";

    private final KnowledgeDocumentMapper documentMapper;

    public List<KnowledgeLibrary> listLibraries() {
        return this.list(new LambdaQueryWrapper<KnowledgeLibrary>()
                .orderByDesc(KnowledgeLibrary::getIsDefault)
                .orderByAsc(KnowledgeLibrary::getCreateTime));
    }

    @Transactional
    public KnowledgeLibrary createLibrary(String name, String description, String createdBy) {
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
        lib.setCreatedBy(createdBy != null ? createdBy : "system");
        lib.setCreateTime(LocalDateTime.now());
        lib.setUpdateTime(LocalDateTime.now());
        this.save(lib);
        log.info("[V2.14.0] 知识库已创建: id={} name={} createdBy={}", lib.getId(), lib.getName(), lib.getCreatedBy());
        return lib;
    }

    @Transactional
    public KnowledgeLibrary updateLibrary(String id, String name, String description) {
        KnowledgeLibrary lib = this.getById(id);
        if (lib == null) {
            throw new IllegalArgumentException("知识库不存在: " + id);
        }
        if (name != null && !name.isBlank()) {
            long dup = this.count(new LambdaQueryWrapper<KnowledgeLibrary>()
                    .eq(KnowledgeLibrary::getName, name.trim())
                    .ne(KnowledgeLibrary::getId, id));
            if (dup > 0) {
                throw new IllegalArgumentException("库名称已存在: " + name.trim());
            }
            lib.setName(name.trim());
        }
        if (description != null) {
            lib.setDescription(description);
        }
        lib.setUpdateTime(LocalDateTime.now());
        this.updateById(lib);
        return lib;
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
            throw new IllegalStateException("默认知识库不允许删除");
        }
        if (EVALS_LIBRARY_ID.equals(id)) {
            throw new IllegalStateException("评测知识库不允许删除（评测资产保护）");
        }
        List<KnowledgeDocument> docs = documentMapper.selectList(new LambdaQueryWrapper<KnowledgeDocument>()
                .eq(KnowledgeDocument::getKbId, id)
                .eq(KnowledgeDocument::getDeleted, 0));
        for (KnowledgeDocument doc : docs) {
            documentMapper.deleteById(doc.getId());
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
