package com.gewu.module.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;

import com.gewu.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 聊天消息实体
 *
 * 对应表：chat_message（PostgreSQL）
 */
@Data
@TableName(value = "chat_message", autoResultMap = true)
public class ChatMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 消息 ID - 自增
     */
    @TableId(type = IdType.AUTO)
    private Long id;

    /**
     * 会话 ID - 关联 chat_session 表
     */
    private String sessionId;

    /**
     * 用户 ID（关联 sys_user）
     */
    private Long userId;

    /**
     * 角色 - system / user / assistant / tool
     */
    private String role;

    /**
     * 消息内容
     */
    private String content;

    /**
     * 内容类型 - text / multimodal
     */
    private String contentType;

    /**
     * 图片 URL 列表（多模态消息，JSONB 存储）
     * 写读经 JsonbTypeHandler 直写 jsonb（Types.OTHER），无需 IMPLICIT CAST
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String imageUrls;

    /**
     * V2.22.2：文档附件名列表（JSONB 数组，与 imageUrls 同构）——
     * 历史消息刷新后用户气泡仍显示文档 chips
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String docNames;

    /**
     * 使用的模型 - 响应时使用的 AI 模型
     */
    private String model;

    /**
     * 本次输入 token 数
     */
    private Integer inputTokens;

    /**
     * 本次输出 token 数
     */
    private Integer outputTokens;

    /**
     * 结束原因
     */
    private String finishReason;

    /**
     * API 请求 ID
     */
    private String requestId;

    /**
     * 智能模式工具调用轨迹（P8a 编排层，JSON 数组字符串：iteration/tool/input/result）
     * 写读经 JsonbTypeHandler 直写 jsonb（Types.OTHER），无需 IMPLICIT CAST
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String toolCalls;

    /**
     * V2.13.2：RAG 检索证据（JSON 数组字符串：chunkId/documentId/docName/quote/score/...）
     * 写读经 JsonbTypeHandler 直写 jsonb；assistant 消息落库时随 SSE evidence 一并写入，
     * 修复刷新后历史 API 无证据、右栏显示「暂无溯源数据」的问题。
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String evidence;

    /**
     * T3 上下文压缩标记 - 1=内容已并入 context_summary（构建 LLM 上下文时跳过）
     */
    private Integer compressed;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;
}
