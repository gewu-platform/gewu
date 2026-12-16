package com.gewu.module.agent.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gewu.module.agent.tools.ToolRisk;
import org.springframework.stereotype.Component;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V2.21.0/C1.1：timezone 的沙箱适配器（第三个 adapter）。
 *
 * <p>timezone 是纯只读工具（城市/时区 → 当前时间），无外部副作用；与 datetime 同策略：
 * 父进程解析城市映射与 ZoneId 并计算时间，结果作为字符串常量注入 JS 表达式原样返回——
 * 保证与直执行路径「调用时刻」语义一致，子进程零依赖 java.time。</p>
 */
@Component
public class TimeZoneSandboxAdapter implements SandboxAdapter {

    private static final DateTimeFormatter FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 与 TimeZoneTool 同源的城市映射（直执行路径唯一权威在该工具内） */
    static final java.util.Map<String, String> CITY_ZONES = java.util.Map.ofEntries(
            java.util.Map.entry("北京", "Asia/Shanghai"),
            java.util.Map.entry("上海", "Asia/Shanghai"),
            java.util.Map.entry("东京", "Asia/Tokyo"),
            java.util.Map.entry("首尔", "Asia/Seoul"),
            java.util.Map.entry("新加坡", "Asia/Singapore"),
            java.util.Map.entry("伦敦", "Europe/London"),
            java.util.Map.entry("巴黎", "Europe/Paris"),
            java.util.Map.entry("纽约", "America/New_York"),
            java.util.Map.entry("洛杉矶", "America/Los_Angeles"),
            java.util.Map.entry("悉尼", "Australia/Sydney"),
            java.util.Map.entry("迪拜", "Asia/Dubai"),
            java.util.Map.entry("莫斯科", "Europe/Moscow"));

    @Override
    public String toolName() {
        return "timezone";
    }

    @Override
    public ToolRisk risk() {
        return ToolRisk.SAFE;
    }

    @Override
    public boolean normalized() {
        return true;
    }

    @Override
    public Map<String, String> prepare(String argumentsJson) {
        String city = extractCity(argumentsJson);
        if (city == null || city.isBlank()) {
            return null; // Runner fail-closed
        }
        String zoneId = CITY_ZONES.getOrDefault(city, city);
        String result;
        try {
            ZoneId zone = ZoneId.of(zoneId);
            ZonedDateTime now = ZonedDateTime.now(zone);
            result = String.format("%s 当前时间：%s（%s）",
                    city, now.format(FORMATTER), zone.getId());
        } catch (Exception e) {
            result = "无法识别的时区：" + city + "。支持城市：" + String.join("/", CITY_ZONES.keySet());
        }
        Map<String, String> task = new LinkedHashMap<>();
        task.put("type", "js");
        task.put("code", "'" + result.replace("\\", "\\\\").replace("'", "\\'")
                .replace("\n", "\\n").replace("\r", "\\r") + "'");
        return task;
    }

    /** 入参提取：优先 city 键，兜底第一个值（与 Runner.extractExpression 同策略） */
    private String extractCity(String argumentsJson) {
        if (argumentsJson == null || argumentsJson.isBlank()) {
            return null;
        }
        try {
            Map<?, ?> m = new ObjectMapper().readValue(argumentsJson, Map.class);
            Object v = m.get("city");
            if (v == null && !m.isEmpty()) {
                v = m.values().iterator().next();
            }
            return v == null ? null : String.valueOf(v);
        } catch (Exception e) {
            return null;
        }
    }
}
