package com.gewu.module.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.chat.entity.ChatSession;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 聊天会话 Mapper
 *
 * <p>SQL 统一收敛在 {@code resources/mapper/chat/ChatSessionMapper.xml}（阿里 Java 规范）。</p>
 */
@Mapper
public interface ChatSessionMapper extends BaseMapper<ChatSession> {

    /** 更新会话消息数量 */
    int updateMessageCount(@Param("id") String id,
                           @Param("messageCount") int messageCount);

    /** 更新会话 Token 统计（累计） */
    int updateTokenStats(@Param("id") String id,
                         @Param("inputTokens") Long inputTokens,
                         @Param("outputTokens") Long outputTokens);

    /** 查询最近 24 小时内活跃的会话（用于会话复用） */
    ChatSession selectActiveRecent();

    /** 根据用户 ID 查询会话列表（按更新时间倒序） */
    List<ChatSession> selectByUserId(@Param("userId") Long userId);

    /** 统计会话数量 */
    int count();
}
