package com.gewu.module.trace;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * V2.12.0 R2/T2.3：trace 导出空实现（自部署无采集端，不引 OTel SDK）。
 * 接入真实导出（OTel GenAI 语义约定等）时替换本 Bean 即可，调用侧零改动。
 */
@Slf4j
@Component
public class NoopTraceExporter implements TraceExporter {

    @Override
    public void export(TraceView trace) {
        // 空实现：预留导出挂点，不产生任何副作用
        log.debug("[Trace] NoopTraceExporter 收到导出请求（未启用外部采集端）：runId={}",
                trace == null ? null : trace.getRunId());
    }
}
