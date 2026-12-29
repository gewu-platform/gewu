package com.gewu.module.knowledge.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.gewu.module.knowledge.entity.KnowledgeDocument;
import com.gewu.module.knowledge.entity.KnowledgeLibrary;
import com.gewu.module.knowledge.mapper.KnowledgeLibraryMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * V2.14.0 R1/T1.3：resolveLibraryDocumentIds 语义切换红线——
 * 未传库列表 = 空集（不注入）；"default" 即默认库业务键（无特判）；
 * 未知/已删库告警过滤，绝不回退全库语义。
 */
@ExtendWith(MockitoExtension.class)
class ResolveLibraryDocumentIdsTest {

    @Mock
    private com.gewu.module.knowledge.mapper.DocumentChunkMapper chunkMapper;
    @Mock
    private KnowledgeLibraryMapper libraryMapper;
    @Mock
    private com.gewu.module.knowledge.mapper.KnowledgeDocumentMapper documentMapper;

    private KnowledgeBaseService service;

    @BeforeAll
    static void initTableInfo() {
        // LambdaQueryWrapper 依赖 MyBatis-Plus 实体 lambda 缓存，纯单测需手动注册
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        assistant.setCurrentNamespace(KnowledgeBaseService.class.getName());
        TableInfoHelper.initTableInfo(assistant, KnowledgeDocument.class);
    }

    @BeforeEach
    void setUp() {
        // 构造器参数序：modelProviderService, chunkMapper, indexingService, libraryMapper, fileStorage, rerankService
        service = new KnowledgeBaseService(null, chunkMapper, null, libraryMapper, null, null, null, null, null);
    }

    private void mockLibraries(String... ids) {
        for (String id : ids) {
            KnowledgeLibrary l = new KnowledgeLibrary();
            l.setId(id);
            l.setIsDefault("default".equals(id) ? 1 : 0);
            when(libraryMapper.selectById(id)).thenReturn(l);
        }
    }

    private void stubDocQuery(List<Long> docIds) {
        // KnowledgeBaseService 继承 ServiceImpl：list() 内部走 baseMapper.selectList，
        // 直接 stub documentMapper 即可（构造器里的 documentMapper 字段未用，ServiceImpl 的
        // baseMapper 属性手动注入）
        ReflectionTestUtils.setField(service, "baseMapper", documentMapper);
        when(documentMapper.selectList(any())).thenReturn(docIds.stream().map(id -> {
            KnowledgeDocument d = new KnowledgeDocument();
            d.setId(id);
            return d;
        }).toList());
    }

    @Test
    void 未传库列表_空集不注入() {
        assertThat(service.resolveLibraryDocumentIds(null)).isEmpty();
        assertThat(service.resolveLibraryDocumentIds(List.of())).isEmpty();
        assertThat(service.resolveLibraryDocumentIds(List.of(" ", ""))).isEmpty();
    }

    @Test
    void default库按真实业务键过滤_无特判全库语义() {
        mockLibraries("default");
        stubDocQuery(List.of(11L, 12L));

        List<Long> out = service.resolveLibraryDocumentIds(List.of("default"));

        assertThat(out).containsExactly(11L, 12L);
    }

    @Test
    void 多库过滤_未知库忽略不回退全库() {
        mockLibraries("kb-finance");
        stubDocQuery(List.of(21L));

        // kb-ghost 未注册 → selectById 返回 null（mock 默认）→ 被过滤
        List<Long> out = service.resolveLibraryDocumentIds(List.of("kb-finance", "kb-ghost"));

        assertThat(out).containsExactly(21L);
    }

    @Test
    void 全部库未知_空集而非全库() {
        // 库都不存在：selectById 返回 null（mock 默认行为）
        assertThat(service.resolveLibraryDocumentIds(List.of("kb-ghost"))).isEmpty();
    }
}
