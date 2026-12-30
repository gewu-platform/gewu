package com.gewu.infrastructure.pii;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * V2.12.0 R3/T3.2：PII 出站脱敏过滤器。
 *
 * <p>可配置正则规则集（手机号/身份证/邮箱内置，支持 name=regex 自定义规则），
 * 作用于「回答出站」（chatStream done 事件前）与「日志写入」（llm_call_log 摘要）。</p>
 *
 * <p><b>默认关闭</b>（自部署信任边界内无害，取舍记录见 V2.12.0-PLAN R3）：
 * {@code GEWU_PII_REDACT_ENABLED=false}；开关关闭时 {@link #redact(String)} 恒等返回，零影响。</p>
 *
 * <p>规则集 {@code GEWU_PII_REDACT_RULES}：逗号分隔。条目为内置规则名（phone/idcard/email）
 * 或 {@code name=regex} 自定义规则；置空表示启用全部内置规则。默认 phone,idcard,email。</p>
 */
@Slf4j
@Service
public class PiiRedactionService {

    /** 出站脱敏占位文本：命中规则后替换为该标记（保留可读性，不回传原文） */
    public static final String MASK_SUFFIX = "已脱敏";

    /** 内置规则：中国大陆手机号（11 位，1 开头，前后非数字） */
    static final String RULE_PHONE = "(?<!\\d)1[3-9]\\d{9}(?!\\d)";
    /** 内置规则：18 位身份证号（末位可为 X/x，前后非数字） */
    static final String RULE_IDCARD = "(?<!\\d)\\d{17}[\\dXx](?!\\d)";
    /** 内置规则：常见邮箱地址 */
    static final String RULE_EMAIL = "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}";

    private final Map<String, String> builtinRules = new LinkedHashMap<>();

    @Value("${gewu.pii-redact.enabled:false}")
    private boolean enabled;

    @Value("${gewu.pii-redact.rules:phone,idcard,email}")
    private String rules;

    private final List<CompiledRule> compiled = new ArrayList<>();

    public PiiRedactionService() {
        builtinRules.put("phone", RULE_PHONE);
        builtinRules.put("idcard", RULE_IDCARD);
        builtinRules.put("email", RULE_EMAIL);
    }

    @PostConstruct
    void compileRules() {
        compiled.clear();
        if (!enabled) {
            log.info("[PII] 出站脱敏未启用（gewu.pii-redact.enabled=false），零影响");
            return;
        }
        List<String> names = new ArrayList<>();
        if (rules == null || rules.isBlank()) {
            names.addAll(builtinRules.keySet());
        } else {
            for (String entry : rules.split(",")) {
                String item = entry.trim();
                if (!item.isEmpty()) {
                    names.add(item);
                }
            }
        }
        for (String name : names) {
            if (name.contains("=")) {
                int idx = name.indexOf('=');
                String ruleName = name.substring(0, idx).trim();
                String regex = name.substring(idx + 1).trim();
                if (ruleName.isEmpty() || regex.isEmpty()) {
                    log.warn("[PII] 非法自定义规则已跳过：{}", name);
                    continue;
                }
                try {
                    compiled.add(new CompiledRule(ruleName, Pattern.compile(regex)));
                } catch (java.util.regex.PatternSyntaxException e) {
                    // 自定义正则非法：跳过而非阻断启动（脱敏是治理增强，不应成为可用性单点）
                    log.warn("[PII] 自定义规则正则非法已跳过：{}，err={}", name, e.getMessage());
                }
            } else if (builtinRules.containsKey(name)) {
                compiled.add(new CompiledRule(name, Pattern.compile(builtinRules.get(name))));
            } else {
                log.warn("[PII] 未知规则名已跳过：{}（内置：{}，或用 name=regex 自定义）",
                        name, builtinRules.keySet());
            }
        }
        log.info("[PII] 出站脱敏已启用，生效规则：{}",
                compiled.stream().map(CompiledRule::name).toList());
    }

    /**
     * 脱敏入口：开关关闭或输入为空时恒等返回（零影响红线）。
     */
    public String redact(String text) {
        if (!enabled || text == null || text.isEmpty() || compiled.isEmpty()) {
            return text;
        }
        String result = text;
        for (CompiledRule rule : compiled) {
            result = rule.pattern().matcher(result).replaceAll("[" + rule.name() + ":" + MASK_SUFFIX + "]");
        }
        return result;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /** 流式滑动缓冲尾部长度（配置 gewu.pii-redact.stream-margin；需 ≥ 最长 PII 模式长度，内置最长 email 约 64） */
    @Value("${gewu.pii-redact.stream-margin:64}")
    private int streamMargin;

    /**
     * V3.0.0 R7/T7.1：流式 delta 有状态滑动缓冲过滤器（每流一个，{@link #newStreamFilter()} 创建）。
     *
     * <p>原理：新 chunk 追加进尾部缓冲；只对「不可能再被跨边界匹配」的安全前缀（长度 = 缓冲 - margin）
     * 脱敏下发，尾部随新 chunk 滚动；{@link StreamFilter#flush()} 在流收尾时冲刷终检。
     * 与 {@link #redact(String)} 共用同一规则集——分段脱敏结果与整段终稿脱敏一致（单测保证）。</p>
     */
    public StreamFilter newStreamFilter() {
        return new StreamFilter(Math.max(streamMargin, 8));
    }

    public class StreamFilter {

        private final StringBuilder pending = new StringBuilder();
        private final int margin;

        StreamFilter(int margin) {
            this.margin = margin;
        }

        /** 推入一个 delta chunk；返回可安全下发的脱敏前缀（无安全前缀时返回空串，调用方需跳过空事件） */
        public String push(String chunk) {
            if (chunk == null || chunk.isEmpty()) {
                return "";
            }
            if (!enabled || compiled.isEmpty()) {
                return chunk; // 关闭旁路：恒等透传（零影响红线）
            }
            pending.append(chunk);
            int cut = pending.length() - margin;
            if (cut <= 0) {
                return "";
            }
            // R7/T7.1 修正：发射点 = len - margin（保守未定型尾区），再逐规则将「跨界匹配」
            // （start < cut < end——含未来字符可延长的未定型贪婪匹配）回退到匹配起点，
            // 保证已下发字符不可能属于后续才会被命中的 PII；发射区匹配在完整 pending 上
            // 贪心判定（最大化），与整段终稿脱敏同一匹配集（一致性单测保证）。
            boolean changed = true;
            while (changed) {
                changed = false;
                for (CompiledRule rule : compiled) {
                    java.util.regex.Matcher m = rule.pattern().matcher(pending);
                    while (m.find()) {
                        if (m.start() < cut && m.end() > cut) {
                            cut = m.start();
                            changed = true;
                        }
                        if (m.end() == m.start()) {
                            break; // 防零长匹配死循环
                        }
                    }
                }
            }
            if (cut <= 0) {
                return "";
            }
            String out = redact(pending.substring(0, cut));
            pending.delete(0, cut);
            return out;
        }

        /** 流收尾冲刷：剩余缓冲整段终检后下发（与 done 终稿同规则集） */
        public String flush() {
            if (pending.length() == 0) {
                return "";
            }
            String rest = redact(pending.toString());
            pending.setLength(0);
            return rest;
        }
    }

    private record CompiledRule(String name, Pattern pattern) {
    }
}
