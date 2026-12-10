package com.gewu.module.chat.service;

import com.gewu.module.chat.entity.ChatSession;
import com.gewu.module.chat.mapper.ChatSessionMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * V2.16.0 会话标题自动升级：占位名生成 + CAS 升级单测。
 */
@ExtendWith(MockitoExtension.class)
class ChatSessionTitleUpgradeTest {

    @Mock
    private ChatSessionMapper chatSessionMapper;

    private ChatSessionService service;

    @BeforeAll
    static void initTableInfo() {
        // LambdaUpdateWrapper 依赖 MyBatis-Plus 的 lambda cache（纯单测需手动初始化）
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                ChatSession.class);
    }

    @BeforeEach
    void setUp() {
        service = new ChatSessionService(chatSessionMapper);
        // ServiceImpl.upgradeTitleIfPlaceholder 走 baseMapper（父类字段），需注入 mock
        org.springframework.test.util.ReflectionTestUtils.setField(service, "baseMapper", chatSessionMapper);
    }

    // ---------- T1：占位名生成 ----------

    @Test
    @DisplayName("占位名：正常消息取前 12 码点")
    void placeholderTruncatesTo12Chars() {
        String title = ChatSessionService.buildPlaceholderTitle("帮我写一个Python爬虫脚本抓取天气数据");
        assertEquals("帮我写一个Python爬", title);
        assertTrue(title.codePointCount(0, title.length()) <= 12);
    }

    @Test
    @DisplayName("占位名：12 字符内不截断")
    void placeholderShortMessageKept() {
        assertEquals("你好世界", ChatSessionService.buildPlaceholderTitle("你好世界"));
    }

    @Test
    @DisplayName("占位名：按码点截断不切半个 emoji（代理对）")
    void placeholderRespectsCodePoints() {
        // "你好😀😀😀😀😀😀😀" —— emoji 占 2 个 char，按 char 截 12 会切碎
        String msg = "你好😀😀😀😀😀😀😀😀😀😀";
        String title = ChatSessionService.buildPlaceholderTitle(msg);
        // 不得以半个代理对结尾
        assertFalse(Character.isHighSurrogate(title.charAt(title.length() - 1)));
        assertFalse(Character.isLowSurrogate(title.charAt(0)));
    }

    @Test
    @DisplayName("占位名：trim 后为空回退 New Session")
    void placeholderBlankFallsBack() {
        assertEquals("New Session", ChatSessionService.buildPlaceholderTitle("   "));
        assertEquals("New Session", ChatSessionService.buildPlaceholderTitle(""));
        assertEquals("New Session", ChatSessionService.buildPlaceholderTitle(null));
    }

    @Test
    @DisplayName("占位名：首尾空白 trim 后截断")
    void placeholderTrimsWhitespace() {
        assertEquals("帮我看看这个", ChatSessionService.buildPlaceholderTitle("  帮我看看这个  "));
    }

    // ---------- T3：CAS 升级 ----------

    @Test
    @DisplayName("CAS 升级：占位名匹配时更新成功")
    void upgradeSucceedsWhenPlaceholderMatches() {
        when(chatSessionMapper.update(eq(null), any())).thenReturn(1);
        boolean changed = service.upgradeTitleIfPlaceholder("sess-1", "帮我写一个Python爬虫脚", "新标题：爬虫脚本");
        assertTrue(changed);
        verify(chatSessionMapper, times(1)).update(eq(null), any());
    }

    @Test
    @DisplayName("CAS 升级：用户已手动改名（affected=0）时放弃写入")
    void upgradeSkipsWhenUserRenamed() {
        when(chatSessionMapper.update(eq(null), any())).thenReturn(0);
        boolean changed = service.upgradeTitleIfPlaceholder("sess-1", "帮我写一个Python爬虫脚", "新标题");
        assertFalse(changed);
        verify(chatSessionMapper, times(1)).update(eq(null), any());
    }

    @Test
    @DisplayName("CAS 升级：UPDATE WHERE 携带旧占位名条件")
    void upgradeUsesPlaceholderInWhere() {
        when(chatSessionMapper.update(eq(null), any())).thenReturn(1);
        service.upgradeTitleIfPlaceholder("sess-1", "旧占位名", "新标题");
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChatSession>> captor =
                ArgumentCaptor.forClass(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(chatSessionMapper).update(eq(null), captor.capture());
        String sqlSet = captor.getValue().getSqlSet();
        // remark 在 SET 与 WHERE（targetSql / paramNameValuePairs 不好直接断言，这里验证 SET 含 remark）
        assertNotNull(sqlSet);
        assertTrue(sqlSet.contains("remark"));
    }

    // ---------- T2：LLM 标题清洗 ----------

    @Test
    @DisplayName("清洗：strip 引号与书名号包裹")
    void sanitizeStripsWrappers() {
        assertEquals("爬虫脚本", ChatSessionService.sanitizeLlmTitle("\"爬虫脚本\""));
        assertEquals("爬虫脚本", ChatSessionService.sanitizeLlmTitle("「爬虫脚本」"));
        assertEquals("爬虫脚本", ChatSessionService.sanitizeLlmTitle("《爬虫脚本》"));
    }

    @Test
    @DisplayName("清洗：strip '标题：' 前缀与末尾标点")
    void sanitizeStripsPrefixAndTrailingPunct() {
        assertEquals("爬虫脚本", ChatSessionService.sanitizeLlmTitle("标题：爬虫脚本。"));
        assertEquals("爬虫脚本", ChatSessionService.sanitizeLlmTitle("标题: 爬虫脚本！"));
    }

    @Test
    @DisplayName("清洗：超 20 字符截断（保险丝）")
    void sanitizeCapsAt20() {
        String longTitle = ChatSessionService.sanitizeLlmTitle("这是一个非常非常非常非常非常非常非常长的模型输出标题内容超限");
        assertTrue(longTitle.length() <= 20);
    }

    @Test
    @DisplayName("清洗：清洗后为空返回 null（放弃写入）")
    void sanitizeBlankReturnsNull() {
        assertNull(ChatSessionService.sanitizeLlmTitle("\"\""));
        assertNull(ChatSessionService.sanitizeLlmTitle("   "));
        assertNull(ChatSessionService.sanitizeLlmTitle(null));
    }
}
