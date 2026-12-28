package com.gewu.module.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 聊天会话实体
 *
 * 对应表：chat_session（PostgreSQL）
 */
@Data
@TableName("chat_session")
public class ChatSession implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 会话 ID - UUID 格式
     */
    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    /**
     * 用户 ID（关联 sys_user，多用户场景使用）
     */
    private Long userId;

    /**
     * 模式 - text:文本模式 / multimodal:多模态模式
     */
    private String mode;

    /**
     * 使用的模型 - 如 volc-lite-endpoint
     */
    private String model;

    /**
     * V2.24.0 R5 T5.1：会话 pin 模型（用户手选，严格语义：失败不回退；NULL=跟随默认 fallback 链）
     */
    private String pinnedModel;

    /**
     * 系统提示词 - 角色设定和对话规则
     */
    private String systemPrompt;

    /**
     * 消息数量 - 会话中的消息总数
     */
    private Integer messageCount;

    /**
     * 输入 token 总数 - 累计输入 token 数
     */
    private Long inputTokens;

    /**
     * 输出 token 总数 - 累计输出 token 数
     */
    private Long outputTokens;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 最后更新时间
     */
    private LocalDateTime updateTime;

    /**
     * 是否删除 - 0:未删除 / 1:已删除（软删除）
     */
    @TableLogic
    private Integer isDeleted;

    /**
     * T2.2：会话分组名（NULL = 未分组「默认」组；分组删除时会话回落默认）
     */
    private String groupName;

    /**
     * T3 上下文压缩：滚动摘要（compact 产物；构建 LLM 上下文时置顶注入）
     */
    private String contextSummary;
    /** V1.1.0 C1: 父会话 ID（NULL = 顶层会话） */
    private String parentSessionId;

    /**
     * 备注
     */
    private String remark;
}
