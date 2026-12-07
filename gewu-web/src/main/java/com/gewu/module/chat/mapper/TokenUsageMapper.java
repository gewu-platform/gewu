package com.gewu.module.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.gewu.module.chat.entity.TokenUsage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * Token 使用统计 Mapper
 *
 * <p>SQL 统一收敛在 {@code resources/mapper/chat/TokenUsageMapper.xml}（阿里 Java 规范）。</p>
 */
@Mapper
public interface TokenUsageMapper extends BaseMapper<TokenUsage> {

    /** 会话级统计（input/output/total 求和 + 成本求和） */
    TokenUsage statsBySessionId(@Param("sessionId") String sessionId);
}
