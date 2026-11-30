package com.gewu.module.memory.dto;

import lombok.Data;

/**
 * V2.11.0 R4：手动新增记忆请求体
 *
 * category 取值 fact|preference|decision；source 由服务端固定 manual，
 * source=auto（会话结束 LLM 抽取）本批次仅预留，不接收外部传入。
 */
@Data
public class MemoryEntryRequest {

    private String content;

    private String category;

    /** 可选：绑定 Agent ID，null 表示用户全局记忆 */
    private String agentId;

    /** 可选：来源会话 ID（手动新增时由前端带入说明上下文） */
    private String sessionId;
}
