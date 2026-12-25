package com.gewu.module.memory.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * V2.11.0 R4 T4.1：长期记忆条目（跨会话记忆）
 *
 * <p>对应表 memory_entry（PostgreSQL，embedding 为 pgvector 无 typmod vector——V2.17.x/C8
 * 维度自由：列不再焊死 2048，配合 dimension 列过滤防混维比较；完整拆表挂触发条件见 ROADMAP）。
 * embedding 在实体中为 pgvector 文本形式，可空（pending/failed 中间态）；
 * 所有写向量操作走 MemoryEntryMapper 的自定义 SQL 显式 CAST(... AS vector)，
 * 禁止经 BaseMapper 以 varchar 写入。</p>
 */
@Data
@TableName("memory_entry")
public class MemoryEntry {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属用户（认证用户本人维度） */
    private Long userId;

    /** 绑定的 Agent ID（null=用户全局记忆，对所有 Agent 生效） */
    private String agentId;

    /** 记忆正文 */
    private String content;

    /** 类别：fact|preference|decision */
    private String category;

    /** 来源：manual|auto（auto=会话结束 LLM 抽取，本批次预留） */
    private String source;

    /** V2.23.0 MA1：来源闭集 manual|agent|untrusted|system（分类保守：来源不明按 untrusted，绝不默认 agent） */
    private String origin;

    /** V2.23.0 MA5：替代锚（主题归一化键，新观察替代旧事实而非堆积；NULL=不参与替代） */
    private String supersessionKey;

    /** 来源会话 ID（auto 沉淀时记录） */
    private String sessionId;

    /** 向量文本（pgvector 字面量），可为 null */
    private String embedding;

    /** V2.17.x/C8：向量维度（产出该向量的 embedding 模型维度；检索按 query 维度过滤防混维比较） */
    private Integer dimension;

    /** 向量状态：pending|done|failed */
    private String embeddingStatus;

    /** V2.17.x/M-8：防投毒保护位（列名 protected；manual=1 受保护，auto 沉淀流程禁止改写/删除） */
    @com.baomidou.mybatisplus.annotation.TableField("protected")
    private Integer protectedFlag;

    /** 是否参与检索与注入：1=启用 0=禁用 */
    private Integer enabled;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
