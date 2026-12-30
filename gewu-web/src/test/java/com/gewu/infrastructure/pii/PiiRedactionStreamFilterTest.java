package com.gewu.infrastructure.pii;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V3.0.0 R7/T7.3：流式滑动缓冲过滤器单测。
 * 验证点：跨 chunk 命中（分片手机号/身份证）、缓冲冲刷完整性（分段脱敏 == 整段终稿）、
 * 关闭旁路（恒等透传）、markdown 内容边界。
 */
class PiiRedactionStreamFilterTest {

    private PiiRedactionService serviceWith(boolean enabled, String rules) throws Exception {
        PiiRedactionService s = new PiiRedactionService();
        set(s, "enabled", enabled);
        set(s, "rules", rules);
        set(s, "streamMargin", 64);
        s.compileRules();
        return s;
    }

    private void set(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    @Test
    void 关闭旁路_恒等透传() throws Exception {
        PiiRedactionService s = serviceWith(false, "phone,idcard,email");
        var f = s.newStreamFilter();
        assertThat(f.push("联系 13812345678")).isEqualTo("联系 13812345678");
        assertThat(f.flush()).isEmpty();
    }

    @Test
    void 跨chunk手机号_下发不含明文_冲刷后命中() throws Exception {
        PiiRedactionService s = serviceWith(true, "phone");
        var f = s.newStreamFilter();
        // 分片：13|80003850 → 手机号 1380003850x 跨 chunk 边界
        String out1 = f.push("他的号码是 138");
        String out2 = f.push("00038500，明天联系。");
        String out3 = f.flush();
        String streamed = out1 + out2 + out3;
        // 明文号码不得完整出现在任何下发片段
        assertThat(streamed).doesNotContain("13800038500");
        assertThat(streamed).contains("[phone:已脱敏]");
    }

    @Test
    void 分段脱敏与整段终稿一致_冲刷完整性() throws Exception {
        PiiRedactionService s = serviceWith(true, "phone,idcard,email");
        var f = s.newStreamFilter();
        String full = "联系张三 13812345678，邮箱 zhang.san@corp.example.com，"
                + "证件 110101199003077758，备注见 **附件一**。";
        // 逐 3 字符推送（模拟逐 token 流）
        StringBuilder streamed = new StringBuilder();
        for (int i = 0; i < full.length(); i += 3) {
            streamed.append(f.push(full.substring(i, Math.min(i + 3, full.length()))));
        }
        streamed.append(f.flush());
        assertThat(streamed.toString()).isEqualTo(s.redact(full));
    }

    @Test
    void 尾部缓冲不足margin时不提前下发() throws Exception {
        PiiRedactionService s = serviceWith(true, "phone,idcard,email");
        var f = s.newStreamFilter();
        // 不足 margin（64）时全部缓存在尾部，不下发
        assertThat(f.push("短文本")).isEmpty();
        // flush 后完整下发（脱敏后）
        assertThat(f.flush()).isEqualTo("短文本");
    }

    @Test
    void markdown内容边界_代码块内PII同样脱敏() throws Exception {
        PiiRedactionService s = serviceWith(true, "phone,idcard,email");
        var f = s.newStreamFilter();
        String full = "```json\n{\"mobile\": \"13901390000\"}\n```\n";
        StringBuilder streamed = new StringBuilder();
        for (int i = 0; i < full.length(); i += 5) {
            streamed.append(f.push(full.substring(i, Math.min(i + 5, full.length()))));
        }
        streamed.append(f.flush());
        assertThat(streamed.toString()).isEqualTo(s.redact(full));
        assertThat(streamed.toString()).doesNotContain("13901390000");
    }

    @Test
    void 多轮迭代共用过滤器_缓冲跨迭代连续() throws Exception {
        PiiRedactionService s = serviceWith(true, "phone");
        var f = s.newStreamFilter();
        // 迭代 1 结束未 flush（工具调用轮次），迭代 2 继续推——号码跨迭代边界
        String out = f.push("号码 138");
        out += f.push("12345678，");
        out += f.push("然后是邮箱 a@b.com。");
        out += f.flush();
        assertThat(out).doesNotContain("13812345678");
        assertThat(out).contains("[phone:已脱敏]");
    }
}
