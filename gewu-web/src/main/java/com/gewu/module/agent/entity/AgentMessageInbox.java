package com.gewu.module.agent.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Agent 消息收件箱（V3.0.0 R10/TR3）：Bot 间/Bot↔会话互发消息；
 * 消费方为 Bot 执行时注入（unread → consumed）与 @提及唤起。
 */
@Data
@TableName("agent_message_inbox")
public class AgentMessageInbox implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long tenantId;

    /** 收件 Agent id（bot 或普通 agent） */
    private String toAgentId;

    /** user:{username} / bot:{botId} / event:{type} */
    private String fromSource;

    private String content;

    /** 关联会话（可选） */
    private String sessionId;

    /** unread / consumed */
    private String status;

    private String consumedRunId;

    private LocalDateTime createTime;
}
