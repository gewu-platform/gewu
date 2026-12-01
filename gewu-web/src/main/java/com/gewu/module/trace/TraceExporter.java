package com.gewu.module.trace;

/**
 * V2.12.0 R2/T2.3：trace 导出接口抽象（OTel GenAI 导出预留）。
 *
 * <p>取舍记录：不引 OTel SDK（自部署无采集端，等监控栈需求）——
 * 当前仅提供空实现 {@link NoopTraceExporter}；后续接入时实现本接口即可，
 * 回放链路（{@link TraceService}）在聚合完成后调用，无需改动。</p>
 */
public interface TraceExporter {

    /**
     * 导出一次聚合完成的 trace（回放视图）。
     *
     * @param trace 按 runId 聚合的链路视图
     */
    void export(TraceView trace);
}
