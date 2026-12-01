package com.gewu.module.evals.service;

/**
 * V2.12.0 R4 T4.2：回答生成器抽象——评测 runner 主链路经此走真实回答链路。
 *
 * <p>关键约束：单测不得依赖真实 LLM。实现二选一（互斥 Bean，经
 * {@code gewu.evals.answer-generator} 切换）：</p>
 * <ul>
 *   <li>{@link LlmAnswerGenerator}——默认（matchIfMissing）：检索注入 + AgentService.chatSimple
 *       真实回答链路，仅管理端点 POST /api/evals/run-answer 触发；</li>
 *   <li>{@link StubAnswerGenerator}——测试 profile（gewu.evals.answer-generator=stub）：
 *       检索命中回显，无 LLM 依赖；纯单测亦可直接 new 匿名实现注入
 *       {@link AnswerEvalService}（可注入 mock/stub 的主链路形态）。</li>
 * </ul>
 */
public interface AnswerGenerator {

    /**
     * 按提问生成回答（评测链路内调用）。
     *
     * @param query 黄金集用例 query
     * @return 回答全文（实现方自行保证异常不外抛为 LLM 网络抖动以外的错误）
     */
    String generate(String query);

    /** 生成器模式标注（透出进报告，供门禁分层与排查） */
    String mode();
}
