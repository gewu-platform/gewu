package com.gewu.module.agent.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.agent.definition.AgentConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * V2.11.0 R3/T3.2：Agent 级沙箱路径规则（glob 语法，deny 优先）。
 *
 * <p>规则来自 {@link AgentConfig#getSandboxPathAllowlist()} /
 * {@link AgentConfig#getSandboxPathDenylist()}：null/空 = 该侧不限制。
 * 检查对象为工具调用参数中的路径形态字符串（路径语义键名优先，未见键名时取含
 * {@code /}、{@code \ } 或盘符的字符串；URL/expr 等不算路径）。</p>
 *
 * <p>判定顺序：黑名单命中 → 拒绝；否则白名单非空且全部路径均未命中 → 拒绝；
 * 无法从参数中提取路径时放行（无可校验目标）。匹配统一大小写、统一分隔符，
 * 并同时尝试带/不带前导斜杠的写法，兼容 glob 的 {@code **} 前缀习惯。</p>
 *
 * <p>审计与拒绝由上层（AgentService.executeWithDispatch）执行，本类只负责纯判定，
 * 便于单测覆盖 deny 优先等边界。</p>
 */
@Slf4j
@Component
public class SandboxPathGuard {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 明确路径语义的参数键（归一化后小写匹配） */
    private static final Set<String> PATH_KEYS = Set.of(
            "path", "filepath", "file", "filename", "dir", "directory", "folder",
            "target", "targetpath", "dest", "destination", "output", "outputpath",
            "workdir", "cwd", "location", "root", "src", "source");

    /**
     * 校验一次工具调用的参数路径。
     *
     * @return null = 放行；非 null = 违规原因（调用方据此记审计并拒绝执行）
     */
    public String check(AgentConfig config, String toolName, String argumentsJson) {
        if (config == null) {
            return null;
        }
        List<String> allow = config.getSandboxPathAllowlist();
        List<String> deny = config.getSandboxPathDenylist();
        if (isBlank(allow) && isBlank(deny)) {
            return null;
        }
        List<String> paths = extractPaths(argumentsJson);
        if (paths.isEmpty()) {
            return null;
        }
        // deny 优先：任何路径命中任何黑名单规则即拒绝
        if (!isBlank(deny)) {
            for (String path : paths) {
                for (String rule : deny) {
                    if (matches(path, rule)) {
                        return "路径 [" + path + "] 命中沙箱黑名单规则 [" + rule + "]（工具 " + toolName + "）";
                    }
                }
            }
        }
        // 白名单：非空时每条路径都必须命中任一规则（避免多余参数绕过白名单）
        if (!isBlank(allow)) {
            for (String path : paths) {
                boolean hit = false;
                for (String rule : allow) {
                    if (matches(path, rule)) {
                        hit = true;
                        break;
                    }
                }
                if (!hit) {
                    return "路径 [" + path + "] 未命中沙箱白名单规则 " + allow + "（工具 " + toolName + "）";
                }
            }
        }
        return null;
    }

    /**
     * glob 匹配（大小写/分隔符归一；同时尝试带与不带前导斜杠）。
     * 非法 glob 视为该规则不匹配（不阻断业务），并告警。
     */
    public boolean matches(String candidate, String glob) {
        if (candidate == null || glob == null || candidate.isBlank() || glob.isBlank()) {
            return false;
        }
        String c = normalize(candidate);
        String g = normalize(glob);
        for (String cv : variants(c)) {
            for (String gv : variants(g)) {
                try {
                    Path p = FileSystems.getDefault().getPath(cv);
                    if (FileSystems.getDefault().getPathMatcher("glob:" + gv).matches(p)) {
                        return true;
                    }
                } catch (Exception e) {
                    log.warn("[SandboxPathGuard] glob 规则无效：{} → {}", glob, e.getMessage());
                }
            }
        }
        return false;
    }

    /** 从 arguments JSON 中提取候选路径（保序去重） */
    List<String> extractPaths(String argumentsJson) {
        Set<String> out = new LinkedHashSet<>();
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return new ArrayList<>(out);
        }
        Object root;
        try {
            root = objectMapper.readValue(argumentsJson, Object.class);
        } catch (Exception e) {
            // 非 JSON 入参：按原字符串处理（形似路径时仍受规则约束）
            if (looksLikePath(argumentsJson)) {
                out.add(argumentsJson.trim());
            }
            return new ArrayList<>(out);
        }
        collect(root, false, out);
        return new ArrayList<>(out);
    }

    private void collect(Object node, boolean pathKey, Set<String> out) {
        if (node instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String key = e.getKey() == null ? "" : String.valueOf(e.getKey());
                boolean isPathKey = pathKey || PATH_KEYS.contains(normalizeKey(key));
                if (e.getValue() instanceof String s) {
                    if (isPathKey || looksLikePath(s)) {
                        String v = s.trim();
                        if (!v.isEmpty()) {
                            out.add(v);
                        }
                    }
                } else {
                    collect(e.getValue(), isPathKey, out);
                }
            }
        } else if (node instanceof List<?> list) {
            for (Object item : list) {
                collect(item, pathKey, out);
            }
        } else if (node instanceof String s && (pathKey || looksLikePath(s))) {
            String v = s.trim();
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
    }

    private static boolean looksLikePath(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String s = value.trim();
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("data:") || lower.startsWith("jdbc:")) {
            return false;
        }
        return s.contains("/") || s.contains("\\") || s.matches("^[A-Za-z]:[\\\\/].*");
    }

    private static String normalizeKey(String key) {
        return key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private static String normalize(String value) {
        String s = value.trim().replace('\\', '/');
        while (s.contains("//")) {
            s = s.replace("//", "/");
        }
        return s.toLowerCase(Locale.ROOT);
    }

    private static Set<String> variants(String normalized) {
        Set<String> out = new LinkedHashSet<>();
        out.add(normalized);
        if (normalized.startsWith("/")) {
            out.add(normalized.substring(1));
        } else {
            out.add("/" + normalized);
        }
        if (normalized.startsWith("./")) {
            out.add(normalized.substring(2));
        }
        return out;
    }

    private static boolean isBlank(List<String> list) {
        if (list == null || list.isEmpty()) {
            return true;
        }
        for (String s : list) {
            if (s != null && !s.isBlank()) {
                return false;
            }
        }
        return true;
    }
}
