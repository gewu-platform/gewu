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

    private record CompiledRule(String name, Pattern pattern) {
    }
}
