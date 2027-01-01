package com.gewu.module.knowledge.service;

import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.entity.KnowledgeLibrary;
import com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper;
import com.gewu.module.knowledge.mapper.KnowledgeLibraryMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * V2.14.0 R3：库生命周期——级联软删 / 默认库与评测库删除保护 / 名称校验。
 */
@ExtendWith(MockitoExtension.class)
class KnowledgeLibraryServiceTest {

    @Mock
    private KnowledgeLibraryMapper libraryMapper;
    @Mock
    private KnowledgeDocumentMapper documentMapper;
    @Mock
    private KnowledgeBaseService knowledgeBaseService;
    @Mock
    private com.gewu.module.setting.mapper.LlmProviderMapper providerMapper;

    private KnowledgeLibraryService service;

    @BeforeEach
    void setUp() {
        // ServiceImpl 子类：@RequiredArgsConstructor 含 documentMapper + providerMapper + knowledgeBaseService
        // （V2.17.2/A6 新增 baseService 用于删库级联清理；测试传 Mockito mock）
        // （libraryMapper 由基类 baseMapper 属性承接，测试里通过反射注入保证 getById/count 等基类方法可用）
        service = new KnowledgeLibraryService(documentMapper, knowledgeBaseService, providerMapper);
        ReflectionTestUtils.setField(service, "baseMapper", libraryMapper);
    }

    private KnowledgeLibrary lib(String id, int isDefault) {
        KnowledgeLibrary l = new KnowledgeLibrary();
        l.setId(id);
        l.setName(id);
        l.setIsDefault(isDefault);
        return l;
    }

    @Test
    void 删除默认库_拒绝() {
        when(libraryMapper.selectById("default")).thenReturn(lib("default", 1));

        assertThatThrownBy(() -> service.deleteLibrary("default"))
                .isInstanceOf(com.gewu.common.BizException.class)
                .hasMessageContaining("默认知识库不允许删除");
        verify(documentMapper, never()).deleteById(org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void 删除评测库_拒绝() {
        when(libraryMapper.selectById(KnowledgeLibraryService.EVALS_LIBRARY_ID))
                .thenReturn(lib(KnowledgeLibraryService.EVALS_LIBRARY_ID, 0));

        assertThatThrownBy(() -> service.deleteLibrary(KnowledgeLibraryService.EVALS_LIBRARY_ID))
                .isInstanceOf(com.gewu.common.BizException.class)
                .hasMessageContaining("评测知识库不允许删除");
    }

    @Test
    void 级联软删_库与库内全部文档标记删除() {
        KnowledgeLibrary l = lib("kb-1", 0);
        when(libraryMapper.selectById("kb-1")).thenReturn(l);
        KnowledgeDocument d1 = new KnowledgeDocument();
        d1.setId(1L);
        KnowledgeDocument d2 = new KnowledgeDocument();
        d2.setId(2L);
        when(documentMapper.selectList(any())).thenReturn(List.of(d1, d2));

        int removed = service.deleteLibrary("kb-1");

        assertThat(removed).isEqualTo(2);
        // V2.17.2/A6：级联清理复用单文档删除语义（物理清 chunk/向量 + 软删文档 + 删 MinIO 对象），
        // 不再直接 documentMapper.deleteById —— 改为验证 baseService.deleteDocument 逐个调用
        org.mockito.Mockito.verify(knowledgeBaseService).deleteDocument(1L);
        org.mockito.Mockito.verify(knowledgeBaseService).deleteDocument(2L);
        // 库本身软删（removeById(id) → BaseMapper.deleteById(Serializable)，@TableLogic 生成 UPDATE deleted=1）
        verify(libraryMapper).deleteById("kb-1");
    }

    @Test
    void 建库_空名称拒绝() {
        assertThatThrownBy(() -> service.createLibrary("  ", null, "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("库名称不能为空");
    }

    @Test
    void 建库_重名拒绝() {
        when(libraryMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> service.createLibrary("财务库", null, "tester"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("库名称已存在");
    }

    @Test
    void 建库_生成UUID业务键且非默认() {
        when(libraryMapper.selectCount(any())).thenReturn(0L);

        KnowledgeLibrary created = service.createLibrary("财务库", "desc", "tester");

        ArgumentCaptor<KnowledgeLibrary> captor = ArgumentCaptor.forClass(KnowledgeLibrary.class);
        verify(libraryMapper).insert(captor.capture());
        assertThat(captor.getValue().getId()).isNotBlank().isNotEqualTo("default");
        assertThat(captor.getValue().getIsDefault()).isZero();
        assertThat(created.getName()).isEqualTo("财务库");
    }
}
