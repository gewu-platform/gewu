package com.gewu.module.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.chat.entity.ChatMessage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

/**
 * 聊天消息 Mapper
 *
 * <p>SQL 统一收敛在 {@code resources/mapper/chat/ChatMessageMapper.xml}（阿里 Java 规范）。</p>
 */
@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessage> {

    /** 根据会话 ID 查询消息列表（按创建时间升序） */
    List<ChatMessage> selectBySessionId(@Param("sessionId") String sessionId);

    /** 根据会话 ID 查询最新消息（限制数量） */
    List<ChatMessage> selectBySessionIdLimit(@Param("sessionId") String sessionId,
                                             @Param("limit") int limit);

    /** 根据用户 ID 查询消息列表 */
    List<ChatMessage> selectByUserId(@Param("userId") Long userId);

    /** 统计会话消息数量 */
    int countBySessionId(@Param("sessionId") String sessionId);

    /** 删除会话的所有消息 */
    int deleteBySessionId(@Param("sessionId") String sessionId);
}
