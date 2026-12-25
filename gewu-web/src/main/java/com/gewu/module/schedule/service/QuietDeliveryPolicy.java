package com.gewu.module.schedule.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * SC3 静默投递策略（V2.23.0，对标 OpenClaw quiet hours / NO_REPLY 语义）。
 *
 * <p>调度与 Bot 产出的通知按静默时段收敛：静默窗口内非 urgent 产出延后到窗口结束投递，
 * urgent 直接投递。纯进程内实现（无新依赖），窗口可配（后续接用户设置，当前全局默认）。</p>
 *
 * <p>取舍记录：不做 per-user 静默时段（V3.0.0 用户体系后按租户/用户配置）；当前全局
 * 23:00-08:00（对齐 OpenClaw 默认 quiet hours）。</p>
 */
@Slf4j
@Service
public class QuietDeliveryPolicy {

    /** 全局静默窗口（ Asia/Shanghai 服务器时区，与日志/审计一致） */
    static final LocalTime QUIET_START = LocalTime.of(23, 0);
    static final LocalTime QUIET_END = LocalTime.of(8, 0);

    /** 投递优先级：normal（默认）| urgent（静默窗口内也直投） */
    public enum Priority { NORMAL, URGENT }

    /**
     * 投递判定。
     *
     * @return NOW 直投；DEFERRED 延后（调用方挂起投递至窗口结束）
     */
    public Decision decide(Priority priority, LocalDateTime now) {
        if (priority == Priority.URGENT) {
            return Decision.NOW;
        }
        LocalTime t = now.toLocalTime();
        boolean quiet = QUIET_START.isAfter(QUIET_END)
                ? (t.isAfter(QUIET_START) || t.isBefore(QUIET_END))   // 跨午夜窗口
                : (!t.isBefore(QUIET_START) && t.isBefore(QUIET_END));
        return quiet ? Decision.DEFERRED : Decision.NOW;
    }

    /** 静默窗口结束时刻（DEFERRED 的最早放行时间） */
    public LocalDateTime quietEndsAt(LocalDateTime now) {
        LocalTime t = now.toLocalTime();
        if (t.isAfter(QUIET_START) || t.equals(QUIET_START)) {
            return now.toLocalDate().plusDays(1).atTime(QUIET_END);
        }
        return now.toLocalDate().atTime(QUIET_END);
    }

    public enum Decision { NOW, DEFERRED }
}
