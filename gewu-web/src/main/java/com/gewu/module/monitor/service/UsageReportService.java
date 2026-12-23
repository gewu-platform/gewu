package com.gewu.module.monitor.service;

import com.gewu.module.monitor.dto.UsageReportView;
import com.gewu.module.monitor.mapper.LlmCallLogMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 用量报表聚合（T6）。
 *
 * <p>V2.22.0 TC1 增补：本人口径视图——/usage/report view=day 原实现为全平台聚合，
 * 对普通用户开放存在数据面泄露；本方法按 userId 强制过滤，供 /usage/self 端点与
 * 非 ADMIN 的 view=day 回退使用。</p>
 */
@Service
@RequiredArgsConstructor
public class UsageReportService {

    private final LlmCallLogMapper llmCallLogMapper;

    /**
     * 全平台聚合（view=user|agent 仅 ADMIN；view=day 仅 ADMIN 调用）
     */
    public List<UsageReportView> report(String view, Integer days) {
        int n = (days == null || days <= 0) ? 7 : Math.min(days, 90);
        LocalDate start = LocalDate.now().minusDays(n - 1);
        var startTs = start.atStartOfDay();
        var endTs = LocalDate.now().plusDays(1).atStartOfDay();

        return switch (view == null ? "day" : view) {
            case "user" -> llmCallLogMapper.usageByUser(startTs, endTs);
            case "agent" -> llmCallLogMapper.usageByAgent(startTs, endTs);
            default -> llmCallLogMapper.usageByDay(startTs, endTs);
        };
    }

    /**
     * 本人口径按日用量（TC1）：WHERE user_id = #{userId}，上限 90 天
     */
    public List<UsageReportView> selfUsage(Long userId, Integer days) {
        int n = (days == null || days <= 0) ? 30 : Math.min(days, 90);
        LocalDate start = LocalDate.now().minusDays(n - 1);
        var startTs = start.atStartOfDay();
        var endTs = LocalDate.now().plusDays(1).atStartOfDay();
        return llmCallLogMapper.usageByDayForUser(userId, startTs, endTs);
    }
}
