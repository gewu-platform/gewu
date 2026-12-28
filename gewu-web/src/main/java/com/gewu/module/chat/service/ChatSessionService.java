package com.gewu.module.chat.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.gewu.common.BizException;
import com.gewu.common.ErrorCode;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.gewu.module.chat.entity.ChatSession;
import com.gewu.module.chat.mapper.ChatSessionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 聊天会话服务
 * 数据库持久化会话；时间戳由数据库 DEFAULT CURRENT_TIMESTAMP 维护
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatSessionService extends ServiceImpl<ChatSessionMapper, ChatSession> {

    private final ChatSessionMapper chatSessionMapper;

    /**
     * 创建新会话
     */
    @Transactional
    public void createSession(String sessionId, String mode, String model, String systemPrompt, Long userId) {
        createSession(sessionId, mode, model, systemPrompt, userId, null);
    }

    /**
     * V2.13.1 修复：创建会话（原子挂父）——parentSessionId 非空时随 insert 一同落库，
     * 消灭「先建后补」二次 update 的吞异常路径（旧链路挂父失败仅 WARN → 孤儿子会话）。
     * parentSessionId 可空：普通会话传 null 零改变。
     */
    @Transactional
    public void createSession(String sessionId, String mode, String model, String systemPrompt, Long userId,
                              String parentSessionId) {
        ChatSession session = new ChatSession();
        session.setId(sessionId);
        session.setUserId(userId);
        session.setMode(mode != null ? mode : "text");
        session.setModel(model);
        session.setSystemPrompt(systemPrompt);
        session.setMessageCount(0);
        session.setInputTokens(0L);
        session.setOutputTokens(0L);
        // V2.13.1：派发链路原子挂父——级联删除依赖该列，NULL 即孤儿隐患
        if (StringUtils.hasText(parentSessionId)) {
            session.setParentSessionId(parentSessionId);
        }
        session.setIsDeleted(0);
        // create_time/update_time 由数据库 DEFAULT CURRENT_TIMESTAMP 维护

        chatSessionMapper.insert(session);
        log.info("创建会话成功：sessionId={}, userId={}, mode={}, model={}, parentSession={}",
                sessionId, userId, mode, model, session.getParentSessionId());
    }

    /**
     * 获取会话（排除软删除）
     */
    public ChatSession getSession(String sessionId) {
        return baseMapper.selectOne(new LambdaQueryWrapper<ChatSession>()
                .eq(ChatSession::getId, sessionId)
                .eq(ChatSession::getIsDeleted, 0));
    }

    /**
     * V2.24.0 R5 T5.2：会话 pin 模型（用户手选；NULL=跟随默认 fallback 链）。
     * pin 存在且失败 → 严格报错不回退（AgentService failover 分支）。
     */
    public String getPinnedModel(String sessionId) {
        ChatSession s = getSession(sessionId);
        return s != null ? s.getPinnedModel() : null;
    }

    /**
     * V2.24.0 R5 T5.2：写入/清除会话 pin（null = 清除，跟随默认链）。
     * 注意：MyBatis-Plus updateById 忽略 null 字段——清除 pin 必须用 UpdateWrapper 显式 set null。
     */
    public void setPinnedModel(String sessionId, String pinnedModel) {
        if (pinnedModel == null) {
            com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChatSession> uw =
                    new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<ChatSession>()
                            .eq(ChatSession::getId, sessionId)
                            .set(ChatSession::getPinnedModel, null);
            baseMapper.update(null, uw);
            return;
        }
        ChatSession s = getSession(sessionId);
        if (s == null) {
            throw new IllegalArgumentException("会话不存在: " + sessionId);
        }
        s.setPinnedModel(pinnedModel);
        baseMapper.updateById(s);
    }

    /**
     * 更新会话
     */
    @Transactional
    public void updateSession(ChatSession session) {
        // update_time 由数据库在 update 语句里维护（这里显式赋值保证有值）
        chatSessionMapper.updateById(session);
    }

    /**
     * 增加消息计数
     */
    @Transactional
    public void incrementMessageCount(String sessionId) {
        ChatSession session = baseMapper.selectById(sessionId);
        if (session != null) {
            int newCount = (session.getMessageCount() != null ? session.getMessageCount() : 0) + 1;
            chatSessionMapper.updateMessageCount(sessionId, newCount);
        }
    }

    /**
     * 更新 Token 统计
     */
    @Transactional
    public void updateTokenStats(String sessionId, int inputTokens, int outputTokens) {
        chatSessionMapper.updateTokenStats(sessionId, (long) inputTokens, (long) outputTokens);
    }

    /**
     * 删除会话（软删除，@TableLogic 生效）
     */
    @Transactional
    public void deleteSession(String sessionId) {
        chatSessionMapper.deleteById(sessionId);
        log.info("删除会话：sessionId={}", sessionId);
    }

    /**
     * 根据用户 ID 获取会话列表
     */
    public List<ChatSession> getSessionsByUserId(Long userId) {
        return baseMapper.selectList(new LambdaQueryWrapper<ChatSession>()
                .eq(ChatSession::getUserId, userId)
                .eq(ChatSession::getIsDeleted, 0)
                .orderByDesc(ChatSession::getUpdateTime));
    }

    /**
     * V2.8.1 fix：按父会话查询未删除的子会话（派生会话级联删除用）
     */
    public List<ChatSession> getSessionsByParentId(String parentSessionId) {
        return baseMapper.selectList(new LambdaQueryWrapper<ChatSession>()
                .eq(ChatSession::getParentSessionId, parentSessionId)
                .eq(ChatSession::getIsDeleted, 0));
    }

    /**
     * 分页获取会话（未删除的）
     */
    public List<ChatSession> getSessionsByPage(Integer page, Integer size) {
        int offset = (page - 1) * size;
        return baseMapper.selectList(new LambdaQueryWrapper<ChatSession>()
                .eq(ChatSession::getIsDeleted, 0)
                .orderByDesc(ChatSession::getUpdateTime)
                .last("LIMIT " + size + " OFFSET " + offset));
    }

    /**
     * 统计会话数量
     */
    public long getSessionCount() {
        return baseMapper.selectCount(new LambdaQueryWrapper<ChatSession>()
                .eq(ChatSession::getIsDeleted, 0));
    }

    /**
     * T1.2：按用户统计会话数量（列表分页配套）
     */
    public long getSessionCountByUserId(Long userId) {
        return baseMapper.selectCount(new LambdaQueryWrapper<ChatSession>()
                .eq(ChatSession::getUserId, userId)
                .eq(ChatSession::getIsDeleted, 0));
    }

    /**
     * T2.1 重命名：remark 即会话标题（前端 sessionTitle 已按 remark 优先展示）
     */
    /**
     * T3.1 /clear 命令：清空滚动摘要
     */
    public void clearContextSummary(String sessionId) {
        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<com.gewu.module.chat.entity.ChatSession> uw =
                new com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<com.gewu.module.chat.entity.ChatSession>()
                        .eq(com.gewu.module.chat.entity.ChatSession::getId, sessionId)
                        .set(com.gewu.module.chat.entity.ChatSession::getContextSummary, null);
        this.update(uw);
        log.info("清空会话压缩摘要：sessionId={}", sessionId);
    }

    public void renameSession(String sessionId, String remark) {
        ChatSession session = new ChatSession();
        session.setRemark(remark);
        LambdaUpdateWrapper<ChatSession> uw = new LambdaUpdateWrapper<ChatSession>()
                .eq(ChatSession::getId, sessionId)
                .set(ChatSession::getRemark, remark);
        baseMapper.update(null, uw);
    }

    /**
     * V2.16.0 T1：占位名 = 首条用户消息前 {@value #PLACEHOLDER_MAX_CHARS} 字符（按码点截断，
     * 不切半个 emoji 代理对）；trim 后为空回退 'New Session'（V2.8.1 默认名口径延续）。
     * 取代原前端硬编码 PATCH 'New Session'——占位名由后端在首条 exchange 时写入。
     */
    static final int PLACEHOLDER_MAX_CHARS = 12;
    static final String DEFAULT_SESSION_TITLE = "New Session";

    public static String buildPlaceholderTitle(String firstUserMessage) {
        if (firstUserMessage == null) {
            return DEFAULT_SESSION_TITLE;
        }
        String trimmed = firstUserMessage.trim();
        if (trimmed.isEmpty()) {
            return DEFAULT_SESSION_TITLE;
        }
        // 按码点截断：避免切碎 emoji 等增补平面字符的代理对
        int charCount = trimmed.codePointCount(0, trimmed.length());
        int limit = Math.min(charCount, PLACEHOLDER_MAX_CHARS);
        return trimmed.substring(0, trimmed.offsetByCodePoints(0, limit));
    }

    /**
     * V2.16.0 T2：LLM 标题清洗——strip 引号/书名号包裹与"标题："前缀及末尾标点，
     * 超 {@value #LLM_TITLE_MAX_CHARS} 字符截断（模型不听话的保险丝）；清洗后为空返回
     * null（调用方放弃写入，保留占位名）。
     */
    static final int LLM_TITLE_MAX_CHARS = 20;

    public static String sanitizeLlmTitle(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        // strip 包裹符（成对出现时剥首尾）
        String[] pairs = {"\"", "\"", "「", "」", "《", "》", "'", "'"};
        boolean changed = true;
        while (changed && s.length() >= 2) {
            changed = false;
            for (int i = 0; i < pairs.length; i += 2) {
                if (s.startsWith(pairs[i]) && s.endsWith(pairs[i + 1]) && s.length() >= 2) {
                    s = s.substring(1, s.length() - 1).trim();
                    changed = true;
                }
            }
        }
        // strip "标题：" / "标题:" 前缀
        if (s.startsWith("标题：")) {
            s = s.substring(3).trim();
        } else if (s.startsWith("标题:")) {
            s = s.substring(3).trim();
        }
        // strip 末尾句读
        while (!s.isEmpty() && "。，！？!.,；;、~～".indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.isEmpty()) {
            return null;
        }
        int charCount = s.codePointCount(0, s.length());
        if (charCount > LLM_TITLE_MAX_CHARS) {
            s = s.substring(0, s.offsetByCodePoints(0, LLM_TITLE_MAX_CHARS));
        }
        return s;
    }

    /**
     * V2.16.0 T3：CAS 标题升级——仅当 remark 仍等于占位名时写入 LLM 标题。
     * affected=0 说明用户已手动改名（或标题已升级），放弃写入；兼任"只生成一次"闸门，
     * 无需独立标记列。
     *
     * @return true=写入成功；false=放弃（用户已改名/占位名已不在）
     */
    @Transactional
    public boolean upgradeTitleIfPlaceholder(String sessionId, String placeholder, String llmTitle) {
        LambdaUpdateWrapper<ChatSession> uw = new LambdaUpdateWrapper<ChatSession>()
                .eq(ChatSession::getId, sessionId)
                .eq(ChatSession::getRemark, placeholder)
                .set(ChatSession::getRemark, llmTitle)
                // update_time 无 ON UPDATE 触发器（仅 insert DEFAULT），显式赋值维持列表按活跃排序语义
                .set(ChatSession::getUpdateTime, java.time.LocalDateTime.now());
        int affected = baseMapper.update(null, uw);
        if (affected > 0) {
            log.info("会话标题已升级：sessionId={}, '{}' -> '{}'", sessionId, placeholder, llmTitle);
        } else {
            log.info("会话标题升级跳过（占位名已不在，可能用户已手动改名）：sessionId={}", sessionId);
        }
        return affected > 0;
    }

    /**
     * T2.2 归组 / T2.3 移组
     */
    public void setSessionGroup(String sessionId, String groupName) {
        LambdaUpdateWrapper<ChatSession> uw = new LambdaUpdateWrapper<ChatSession>()
                .eq(ChatSession::getId, sessionId)
                .set(ChatSession::getGroupName, groupName);
        baseMapper.update(null, uw);
    }

    /**
     * T2.3 删组：**仅当前用户名下**该组会话回落默认（groupName 置 NULL），组本身无实体
     */
    public int dissolveGroup(String groupName, Long userId) {
        LambdaUpdateWrapper<ChatSession> uw = new LambdaUpdateWrapper<ChatSession>()
                .eq(ChatSession::getGroupName, groupName)
                .eq(ChatSession::getUserId, userId)
                .set(ChatSession::getGroupName, null);
        return baseMapper.update(null, uw);
    }

    /**
     * T2.2 当前用户的分组清单（去重非空）
     */
    public List<String> listGroups(Long userId) {
        return baseMapper.selectList(new LambdaQueryWrapper<ChatSession>()
                .eq(ChatSession::getUserId, userId)
                .eq(ChatSession::getIsDeleted, 0)
                .isNotNull(ChatSession::getGroupName)
                .orderByAsc(ChatSession::getGroupName)
                .last("LIMIT 200"))
                .stream()
                .map(ChatSession::getGroupName)
                .filter(g -> g != null && !g.isBlank())
                .distinct()
                .toList();
    }

    /**
     * T1.3 会话访问闸门：存在性 + 归属校验（admin 放行）。
     * 归属规则：会话 user_id 必须与当前用户一致；user_id 为 NULL 的历史遗留会话仅 admin 可访问。
     */
    public ChatSession ensureAccessible(String sessionId, Long userId, boolean adminBypass) {
        ChatSession session = getSession(sessionId);
        if (session == null) {
            throw new BizException(ErrorCode.SESSION_NOT_FOUND.getCode(), "会话不存在：" + sessionId);
        }
        if (adminBypass) {
            return session;
        }
        if (userId == null || session.getUserId() == null || !userId.equals(session.getUserId())) {
            throw new BizException(403, "无权访问该会话");
        }
        return session;
    }

    /**
     * 获取或创建会话（用于会话复用）
     * 如果存在 24 小时内活跃的会话，则返回该会话；否则创建新会话
     */
    @Transactional
    public String getOrCreateSession(Long userId) {
        ChatSession activeSession = chatSessionMapper.selectActiveRecent();
        if (activeSession != null && (userId == null || userId.equals(activeSession.getUserId()))) {
            log.info("复用活跃会话：sessionId={}, userId={}, lastUpdate={}",
                    activeSession.getId(), userId, activeSession.getUpdateTime());
            return activeSession.getId();
        }

        String sessionId = java.util.UUID.randomUUID().toString();
        createSession(sessionId, "text", null, null, userId);
        log.info("创建新会话（无活跃会话）：sessionId={}, userId={}", sessionId, userId);
        return sessionId;
    }
}
