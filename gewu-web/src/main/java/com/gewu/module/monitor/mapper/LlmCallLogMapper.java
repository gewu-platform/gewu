package com.gewu.module.monitor.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.monitor.dto.HourlyStatView;
import com.gewu.module.monitor.dto.UsageReportView;
import com.gewu.module.monitor.dto.ModelUsageView;
import com.gewu.module.monitor.entity.LlmCallLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * LLM 调用日志 Mapper
 *
 * <p>SQL 统一收敛在 {@code resources/mapper/monitor/LlmCallLogMapper.xml}（阿里 Java 规范）。</p>
 */
@Mapper
public interface LlmCallLogMapper extends BaseMapper<LlmCallLog> {

    /** 今日调用次数 */
    Long countTodayCalls(@Param("startOfDay") LocalDateTime startOfDay);

    /** 今日 token 总消耗 */
    Long sumTodayTokens(@Param("startOfDay") LocalDateTime startOfDay);

    /** 今日费用 */
    BigDecimal sumTodayCost(@Param("startOfDay") LocalDateTime startOfDay);

    /** 今日平均延迟 */
    Double avgTodayLatency(@Param("startOfDay") LocalDateTime startOfDay);

    /** 今日错误率 */
    Double todayErrorRate(@Param("startOfDay") LocalDateTime startOfDay);

    /** 模型使用排行（今日） */
    List<ModelUsageView> modelUsageToday(@Param("startOfDay") LocalDateTime startOfDay);

    /** 24小时调用分布（今日） */
    List<HourlyStatView> hourlyDistributionToday(@Param("startOfDay") LocalDateTime startOfDay);

    /** T6 用量报表：按天聚合（近 N 天） */
    List<UsageReportView> usageByDay(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** T6 用量报表：按用户聚合（llm_call_log.user_id，null 归为未知） */
    List<UsageReportView> usageByUser(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** V2.22.0 TC1：本人口径按日用量（user_id 强制过滤） */
    List<UsageReportView> usageByDayForUser(@Param("userId") Long userId, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** T6 用量报表：按 Agent 聚合 */
    List<UsageReportView> usageByAgent(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    /** T6 配额：用户当日已用 tokens */
    Long sumUserTokensOfDay(@Param("userId") Long userId, @Param("startOfDay") LocalDateTime startOfDay);
}
