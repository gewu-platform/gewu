package com.gewu.infrastructure.pii;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.12.0 R3/T3.2：PII 出站脱敏过滤器。
 * 验证点：开关关闭零影响（恒等返回）；内置规则命中脱敏（手机号/身份证/邮箱）；
 * 规则子集选择；自定义 name=regex 规则。
 */
class PiiRedactionServiceTest {

    private PiiRedactionService serviceWith(boolean enabled, String rules) throws Exception {
        PiiRedactionService s = new PiiRedactionService();
        set(s, "enabled", enabled);
        set(s, "rules", rules);
        // compileRules 为包内可见，测试同包直调
        s.compileRules();
        return s;
    }

    private void set(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    @Test
    void 开关关闭零影响() throws Exception {
        PiiRedactionService s = serviceWith(false, "phone,idcard,email");
        String raw = "联系 13812345678 或 a@b.com，证件 110101199003077758";
        assertThat(s.redact(raw)).isSameAs(raw);
        assertThat(s.redact(null)).isNull();
        assertThat(s.isEnabled()).isFalse();
    }

    @Test
    void 内置规则命中脱敏() throws Exception {
        PiiRedactionService s = serviceWith(true, "phone,idcard,email");
        String out = s.redact("手机 13812345678，邮箱 alice@example.com，身份证 110101199003077758");
        assertThat(out).doesNotContain("13812345678");
        assertThat(out).doesNotContain("alice@example.com");
        assertThat(out).doesNotContain("110101199003077758");
        assertThat(out).contains("[phone:" + PiiRedactionService.MASK_SUFFIX + "]");
        assertThat(out).contains("[email:" + PiiRedactionService.MASK_SUFFIX + "]");
        assertThat(out).contains("[idcard:" + PiiRedactionService.MASK_SUFFIX + "]");
        // 非敏感内容保留
        assertThat(out).contains("手机");
    }

    @Test
    void 规则子集选择_只启用指定规则() throws Exception {
        PiiRedactionService s = serviceWith(true, "phone");
        String out = s.redact("手机 13812345678，邮箱 alice@example.com");
        assertThat(out).doesNotContain("13812345678");
        assertThat(out).contains("alice@example.com"); // email 规则未启用，原样保留
    }

    @Test
    void 自定义规则name等regex生效() throws Exception {
        PiiRedactionService s = serviceWith(true, "secret=内部项目");
        String out = s.redact("这是内部项目代号，请勿外传");
        assertThat(out).contains("[secret:" + PiiRedactionService.MASK_SUFFIX + "]");
        assertThat(out).doesNotContain("内部项目");
    }

    @Test
    void 空规则串启用全部内置规则() throws Exception {
        PiiRedactionService s = serviceWith(true, "");
        String out = s.redact("a@b.com 13900001111");
        assertThat(out).doesNotContain("a@b.com");
        assertThat(out).doesNotContain("13900001111");
    }
}
