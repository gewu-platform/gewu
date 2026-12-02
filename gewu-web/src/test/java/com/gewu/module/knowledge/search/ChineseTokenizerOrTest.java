package com.gewu.module.knowledge.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V2.12.2 C2/R1：toTsQueryOr 与 AND 口径对照单测。
 */
class ChineseTokenizerOrTest {

    @Test
    void toTsQueryKeepsAndSemantics() {
        // 既有 AND 口径零改变（红线：AND 命中充足时行为与 V2.12.1 一致）
        assertEquals("检索&基线&比对", ChineseTokenizer.toTsQuery("检索基线比对？"));
    }

    @Test
    void toTsQueryOrJoinsWithPipe() {
        assertEquals("检索|基线|比对", ChineseTokenizer.toTsQueryOr("检索基线比对？"));
    }

    @Test
    void toTsQueryOrSingleWordHasNoPipe() {
        String q = ChineseTokenizer.toTsQueryOr("报销");
        assertFalse(q.contains("|"));
        assertEquals(ChineseTokenizer.toTsQuery("报销"), q);
    }

    @Test
    void toTsQueryOrEmptyInputReturnsEmpty() {
        assertEquals("", ChineseTokenizer.toTsQueryOr(null));
        assertEquals("", ChineseTokenizer.toTsQueryOr("  "));
        assertEquals("", ChineseTokenizer.toTsQueryOr("。！？"));
    }

    @Test
    void toTsQueryOrSameTokensAsAnd() {
        // 两口径切词一致，仅连接符不同
        String text = "住宿发票遗失了怎么处理";
        List<String> andTokens = List.of(ChineseTokenizer.toTsQuery(text).split("&"));
        List<String> orTokens = List.of(ChineseTokenizer.toTsQueryOr(text).split("\\|"));
        assertEquals(andTokens, orTokens);
        assertTrue(andTokens.size() > 1);
    }
}
