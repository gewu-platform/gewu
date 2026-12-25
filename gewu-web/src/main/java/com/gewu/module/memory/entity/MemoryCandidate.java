package com.gewu.module.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 记忆候选暂存（V2.23.0 MA2，对标 OpenClaw episodic 收集层）。
 *
 * <p>写路径与回复路径分离：会话收尾钩子与压缩前 flush 只写本表（轻量 INSERT，永不阻塞回复）；
 * 后台 consolidation（{@link com.gewu.module.memory.service.MemoryConsolidationService}）是唯一消费方。</p>
 *
 * <p>session-kind 门控（MA3）：cron/子Agent 会话在写入端即被拦截（服务层），本表结构上不应出现
 * session_kind 非 interactive 的行——列为防御性留档，便于审计发现门控失效。</p>
 */
@Data
@TableName("memory_candidate")
public class MemoryCandidate {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String agentId;

    /** 源会话（供 forget 反向剔除，对齐 OpenClaw provenance deletion） */
    private String sessionId;

    /** interactive | cron | subagent（门控依据，入库时即定型） */
    private String sessionKind;

    /** manual | agent | untrusted（同 memory_entry.origin 闭集；system 不入候选） */
    private String origin;

    private String content;

    /** fact | preference | decision（沿用主表口径） */
    private String category;

    /** 替代锚（MA5）：主题归一化键，新观察替代旧事实；NULL=不参与替代 */
    private String supersessionKey;

    /** pending | promoted | rejected（consolidation 终态） */
    private String status;

    /** 晋级后指向 memory_entry.id */
    private Long promoteEntryId;

    @TableField("create_time")
    private LocalDateTime createTime;
}
