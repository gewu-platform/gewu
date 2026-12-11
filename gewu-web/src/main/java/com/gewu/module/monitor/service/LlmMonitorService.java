package com.gewu.module.monitor.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.gewu.client.LangChain4jConfig;
import com.gewu.module.monitor.dto.CallLogQuery;
import com.gewu.module.monitor.dto.HourlyStatView;
import com.gewu.module.monitor.dto.ModelUsageView;
import com.gewu.module.monitor.dto.MonitorStatsView;
import com.gewu.module.monitor.entity.LlmCallLog;
import com.gewu.module.monitor.mapper.LlmCallLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.gewu.infrastructure.redis.RedisCacheService;
import java.time.Duration;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * LLM 调用监控服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LlmMonitorService {

    private final LlmCallLogMapper llmCallLogMapper;
    private final LangChain4jConfig langChain4jConfig;
    private final RedisCacheService redisCacheService;
    // V2.12.0 R3/T3.2：日志写入侧 PII 脱敏（默认关闭零影响，开关与规则见 PiiRedactionService）
    private final com.gewu.infrastructure.pii.PiiRedactionService piiRedactionService;

    /**
     * 记录一次 LLM 调用（同步）
     */
    public void logCall(LlmCallLog logEntry) {
        llmCallLogMapper.insert(logEntry);
        // U4：累加当日配额计数（DB 落库成功后；Redis 仅作快速拒绝加速）
        if (logEntry.getUserId() != null && logEntry.getTotalTokens() > 0) {
            redisCacheService.incrBy(RedisCacheService.KEY_QUOTA_PREFIX + logEntry.getUserId() + ":" + LocalDate.now(),
                    logEntry.getTotalTokens(),
                    Duration.between(LocalDateTime.now(), LocalDate.now().plusDays(1).atStartOfDay()));
        }
        log.debug("记录 LLM 调用：model={}, status={}, tokens={}, latency={}ms",
                logEntry.getModelName(), logEntry.getStatus(),
                logEntry.getTotalTokens(), logEntry.getLatency());
    }

    /**
     * 异步记录调用（不阻塞主流程；monitorExecutor 见 AsyncConfig）。
     * V2.12.0 R2/T2.1：新增带 runId 的重载（runId 为轮次统一 trace 标识，可为 null），
     * 原签名保留转发 null，既有调用方零改变。
     */
    @Async("monitorExecutor")
    public void asyncRecordCall(String sessionId, String modelName, String templateName,
                                int promptTokens, int completionTokens, long latency,
                                String status, String errorMessage,
                                String requestSummary, String responseSummary, Long userId) {
        asyncRecordCall(sessionId, modelName, templateName, promptTokens, completionTokens,
                latency, status, errorMessage, requestSummary, responseSummary, userId, null);
    }

    /**
     * V2.12.0 R2/T2.1：带 runId 的异步记录——主对话轮传 turnRunId，子代理传自身派发 runId（子 span）。
     */
    @Async("monitorExecutor")
    public void asyncRecordCall(String sessionId, String modelName, String templateName,
                                int promptTokens, int completionTokens, long latency,
                                String status, String errorMessage,
                                String requestSummary, String responseSummary, Long userId, String runId) {
        try {
            LlmCallLog entry = new LlmCallLog();
            entry.setSessionId(sessionId);
            entry.setModelName(modelName);
            entry.setTemplateName(templateName);
            entry.setPromptTokens(promptTokens);
            entry.setCompletionTokens(completionTokens);
            entry.setTotalTokens(promptTokens + completionTokens);
            entry.setLatency(latency);
            entry.setStatus(status);
            entry.setErrorMessage(errorMessage);

            // V2.12.0 R3/T3.2：日志写入侧 PII 脱敏（默认关闭时恒等返回）
            requestSummary = piiRedactionService.redact(requestSummary);
            responseSummary = piiRedactionService.redact(responseSummary);
            errorMessage = piiRedactionService.redact(errorMessage);

            // 截断摘要
            entry.setRequestSummary(truncate(requestSummary, 200));
            entry.setResponseSummary(truncate(responseSummary, 500));
            entry.setUserId(userId);
            entry.setRunId(runId);

            // 估算费用
            entry.setCost(estimateCost(modelName, entry.getTotalTokens()));

            llmCallLogMapper.insert(entry);
            // U4：累加当日配额计数（DB 落库成功后）
            if (userId != null && entry.getTotalTokens() > 0) {
                redisCacheService.incrBy(RedisCacheService.KEY_QUOTA_PREFIX + userId + ":" + LocalDate.now(),
                        entry.getTotalTokens(),
                        Duration.between(LocalDateTime.now(), LocalDate.now().plusDays(1).atStartOfDay()));
            }
            log.debug("异步记录 LLM 调用：model={}, tokens={}, latency={}ms",
                    modelName, entry.getTotalTokens(), latency);
        } catch (Exception e) {
            log.error("异步记录 LLM 调用失败：model={}, error={}", modelName, e.getMessage(), e);
        }
    }

    /**
     * 获取监控统计（今日）
     */
    public MonitorStatsView getStats() {
        LocalDateTime startOfDay = LocalDate.now().atStartOfDay();

        MonitorStatsView stats = new MonitorStatsView();
        stats.setTodayCalls(llmCallLogMapper.countTodayCalls(startOfDay));
        stats.setTodayTokens(llmCallLogMapper.sumTodayTokens(startOfDay));
        stats.setTodayCost(llmCallLogMapper.sumTodayCost(startOfDay));
        stats.setAvgLatency(llmCallLogMapper.avgTodayLatency(startOfDay));
        stats.setErrorRate(llmCallLogMapper.todayErrorRate(startOfDay));
        stats.setTopModels(llmCallLogMapper.modelUsageToday(startOfDay));
        stats.setHourlyDistribution(fillMissingHours(
                llmCallLogMapper.hourlyDistributionToday(startOfDay)));

        return stats;
    }

    /**
     * 分页查询调用日志
     */
    public Page<LlmCallLog> queryLogs(CallLogQuery query) {
        LambdaQueryWrapper<LlmCallLog> wrapper = new LambdaQueryWrapper<>();

        if (query.getStartDate() != null) {
            wrapper.ge(LlmCallLog::getCreateTime, query.getStartDate().atStartOfDay());
        }
        if (query.getEndDate() != null) {
            wrapper.le(LlmCallLog::getCreateTime, query.getEndDate().atTime(LocalTime.MAX));
        }
        if (query.getModelName() != null && !query.getModelName().isBlank()) {
            wrapper.eq(LlmCallLog::getModelName, query.getModelName());
        }
        if (query.getStatus() != null && !query.getStatus().isBlank()) {
            wrapper.eq(LlmCallLog::getStatus, query.getStatus());
        }
        // P0/sec-07：userId 过滤（controller 层对非 ADMIN 强制注入，此处仅做等值查询）
        if (query.getUserId() != null) {
            wrapper.eq(LlmCallLog::getUserId, query.getUserId());
        }

        wrapper.orderByDesc(LlmCallLog::getCreateTime);

        int page = query.getPage() != null && query.getPage() > 0 ? query.getPage() : 1;
        int size = query.getSize() != null && query.getSize() > 0 ? query.getSize() : 20;
        Page<LlmCallLog> p = new Page<>(page, size);
        return llmCallLogMapper.selectPage(p, wrapper);
    }

    /**
     * 模型使用排行（今日）
     */
    public List<ModelUsageView> getModelRanking() {
        LocalDateTime startOfDay = LocalDate.now().atStartOfDay();
        return llmCallLogMapper.modelUsageToday(startOfDay);
    }

    /**
     * 估算费用（元）：模型配置里无价格字段时用默认均价
     * 本项目 ModelConfig 无 inputPrice/outputPrice（对齐学习项目简化），默认 0.008 元/千token
     */
    public BigDecimal estimateCost(String model, int totalTokens) {
        if (model == null || totalTokens <= 0) {
            return BigDecimal.ZERO;
        }

        BigDecimal avgPrice = new BigDecimal("0.008");

        return BigDecimal.valueOf(totalTokens)
                .divide(BigDecimal.valueOf(1000), 6, RoundingMode.HALF_UP)
                .multiply(avgPrice);
    }

    /**
     * 截断字符串
     */
    private String truncate(String s, int maxLen) {
        if (s == null) {
            return null;
        }
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }

    /**
     * 填充缺失的小时（0-23），确保返回完整的 24 小时数据
     */
    private List<HourlyStatView> fillMissingHours(List<HourlyStatView> existing) {
        List<HourlyStatView> result = new ArrayList<>(24);
        for (int h = 0; h < 24; h++) {
            HourlyStatView dto = new HourlyStatView();
            dto.setHour(h);
            dto.setCallCount(0L);
            dto.setAvgLatency(0.0);
            result.add(dto);
        }

        if (existing != null) {
            for (HourlyStatView s : existing) {
                if (s.getHour() != null && s.getHour() >= 0 && s.getHour() < 24) {
                    HourlyStatView target = result.get(s.getHour());
                    target.setCallCount(s.getCallCount());
                    target.setAvgLatency(s.getAvgLatency());
                }
            }
        }

        return result;
    }
}
