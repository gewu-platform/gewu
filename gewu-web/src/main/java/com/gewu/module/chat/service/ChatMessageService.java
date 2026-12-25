package com.gewu.module.chat.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.gewu.module.chat.entity.ChatMessage;
import com.gewu.module.chat.mapper.ChatMessageMapper;
import com.gewu.infrastructure.storage.FileStorage;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 聊天消息服务
 * 时间戳由数据库 DEFAULT CURRENT_TIMESTAMP 维护
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatMessageService extends ServiceImpl<ChatMessageMapper, ChatMessage> {

    private final ChatMessageMapper chatMessageMapper;
    /** V2.17.2/A4：历史消息图片 key → 预签名 URL 二次签名 */
    private final FileStorage fileStorage;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 保存消息（通用方法）
     */
    @Transactional
    public ChatMessage saveMessage(String sessionId, String role, String content, String contentType,
                                   String imageUrls, String model, Integer inputTokens,
                                   Integer outputTokens, String finishReason, String requestId, Long userId) {
        return saveMessage(sessionId, role, content, contentType,
                imageUrls, model, inputTokens,
                outputTokens, finishReason, requestId, userId, null);
    }

    /**
     * 保存消息（P8a 编排层扩展：智能模式带工具调用轨迹 toolCalls JSON）
     */
    @Transactional
    public ChatMessage saveMessage(String sessionId, String role, String content, String contentType,
                                   String imageUrls, String model, Integer inputTokens,
                                   Integer outputTokens, String finishReason, String requestId, Long userId,
                                   String toolCalls) {
        return saveMessage(sessionId, role, content, contentType, imageUrls, model, inputTokens,
                outputTokens, finishReason, requestId, userId, toolCalls, null);
    }

    /**
     * V2.13.2：保存消息（RAG 证据持久化）——assistant 落库时随 toolCalls 一并写入 evidence JSON。
     */
    @Transactional
    public ChatMessage saveMessage(String sessionId, String role, String content, String contentType,
                                   String imageUrls, String model, Integer inputTokens,
                                   Integer outputTokens, String finishReason, String requestId, Long userId,
                                   String toolCalls, String evidence) {
        return saveMessage(sessionId, role, content, contentType, imageUrls, model, inputTokens,
                outputTokens, finishReason, requestId, userId, toolCalls, evidence, null);
    }

    /**
     * V2.22.2：保存消息（文档附件名持久化）——user 落库时写入 doc_names jsonb，
     * 历史消息刷新后用户气泡仍显示文档 chips（对齐 openclaw 附件可见性）。
     */
    @Transactional
    public ChatMessage saveMessage(String sessionId, String role, String content, String contentType,
                                   String imageUrls, String model, Integer inputTokens,
                                   Integer outputTokens, String finishReason, String requestId, Long userId,
                                   String toolCalls, String evidence, java.util.List<String> docNames) {
        ChatMessage message = new ChatMessage();
        message.setSessionId(sessionId);
        message.setUserId(userId);
        message.setRole(role);
        message.setContent(content);
        message.setContentType(contentType);
        message.setImageUrls(imageUrls);
        message.setModel(model);
        message.setInputTokens(inputTokens);
        message.setOutputTokens(outputTokens);
        message.setFinishReason(finishReason);
        message.setRequestId(requestId);
        message.setToolCalls(toolCalls);
        message.setEvidence(evidence);
        // V2.22.2：文档附件名 jsonb 落库（null = 无附件）
        if (docNames != null && !docNames.isEmpty()) {
            try {
                message.setDocNames(objectMapper.writeValueAsString(docNames));
            } catch (Exception e) {
                log.warn("docNames 序列化失败（跳过）：{}", e.getMessage());
            }
        }
        // create_time 由数据库 DEFAULT CURRENT_TIMESTAMP 维护

        chatMessageMapper.insert(message);
        log.info("保存消息成功：sessionId={}, userId={}, role={}, contentLength={}",
                sessionId, userId, role, content != null ? content.length() : 0);
        return message;
    }

    /**
     * 根据会话 ID 获取消息列表
     */
    public List<ChatMessage> getMessagesBySessionId(String sessionId) {
        List<ChatMessage> messages = chatMessageMapper.selectBySessionId(sessionId);
        // V2.17.2/A4：历史消息的 imageUrls 存的是 object key（流式路径 toJsonArray(imageKeys)），
        // 直接返回前端渲染 <img src=key> 会 403（MinIO key 非 URL）；读取时动态签名（7 天有效期）。
        // 兼容历史行：已是 http(s) URL 的旧数据原样保留。
        for (ChatMessage m : messages) {
            m.setImageUrls(presignImageUrls(m.getImageUrls()));
        }
        return messages;
    }

    /**
     * V2.17.2/A4：imageUrls JSON 数组内逐项预签名。
     * 解析失败/非数组原样返回（不阻断消息历史）；单项签名失败降级保留原值。
     */
    @SuppressWarnings("unchecked")
    private String presignImageUrls(String imageUrlsJson) {
        if (imageUrlsJson == null || imageUrlsJson.isBlank()
                || !imageUrlsJson.trim().startsWith("[")) {
            return imageUrlsJson;
        }
        try {
            List<String> items = objectMapper.readValue(imageUrlsJson, new TypeReference<List<String>>() {});
            List<String> signed = new java.util.ArrayList<>(items.size());
            boolean changed = false;
            for (String item : items) {
                if (item != null && !item.isBlank() && !item.startsWith("http://") && !item.startsWith("https://")) {
                    try {
                        signed.add(fileStorage.publicUrl(item));
                        changed = true;
                    } catch (Exception e) {
                        log.warn("[A4] 图片签名失败（保留原值）：key={}, err={}", item, e.getMessage());
                        signed.add(item);
                    }
                } else {
                    signed.add(item);
                }
            }
            return changed ? objectMapper.writeValueAsString(signed) : imageUrlsJson;
        } catch (Exception e) {
            log.warn("[A4] imageUrls 解析失败（原样返回）：err={}", e.getMessage());
            return imageUrlsJson;
        }
    }

    /**
     * 删除会话消息
     */
    @Transactional
    public void deleteBySessionId(String sessionId) {
        chatMessageMapper.deleteBySessionId(sessionId);
        log.info("删除会话消息：sessionId={}", sessionId);
    }

    /**
     * T3.1 /clear 命令：清空历史后重置压缩标记（新对话从零开始）
     */
    public void markAllCompressed(String sessionId) {
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChatMessage> uw =
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChatMessage>()
                        .eq(ChatMessage::getSessionId, sessionId)
                        .set(ChatMessage::getCompressed, 0);
        this.update(uw);
        log.info("重置会话压缩标记：sessionId={}", sessionId);
    }
}
