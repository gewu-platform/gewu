package com.gewu.module.agent.definition;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Agent 配置（精简）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AgentConfig {

    /** 使用的模型 ID（空 = 当前激活模型） */
    private String modelId;

    /** 最大迭代次数 */
    @Builder.Default
    private Integer maxIterations = 10;

    /** 温度参数 */
    @Builder.Default
    private Double temperature = 0.7;

    /** 最大 token 数 */
    @Builder.Default
    private Integer maxTokens = 4096;

    /**
     * 工具调用审批策略（P8b 审批管控，页面可配置）：
     * null = 继承工具级默认（search 等需审批，只读工具放行）
     * true = 该 Agent 所有工具调用都需审批
     * false = 该 Agent 免审批（仅限可信 Agent，页面标注风险提示）
     */
    @Builder.Default
    private Boolean requireApproval = null;

    /** T5 知识库绑定：定义级默认检索文档 ID 列表（chat 请求未指定时回退使用） */
    private java.util.List<Long> knowledgeDocumentIds;

    /** T5 定义级默认检索条数（1-10，空 = 编排层默认 4） */
    private Integer ragTopK;

    /**
     * V2.14.0 R1：库级知识绑定指向真实库实体（knowledge_library）。
     * 可多选；null/空 = 未绑定（不注入知识，V2.14.0 起无全库检索语义）。
     * "default" 即默认库业务键（V15 seed），存量配置零迁移兼容。
     */
    private java.util.List<String> knowledgeBaseIds;

    /**
     * V2.14.0 T2.1：Agent 级相似度阈值覆写（0~1，null = 走全局配置
     * langchain4j.knowledge.similarity-threshold）。RAG 注入与库级检索统一生效。
     */
    private Double ragSimilarityThreshold;

    /**
     * V2.16.0 引证门槛③（弹性校准）：Agent 级引证质量门槛覆写（0~1，null = 全局默认 0.55）。
     * 绝对阈值在不同 embedding 模型下分数分布会漂移（BGE 类模型分数集中在 0.5~0.65，
     * 业界建议按库的分数分布校准）——库级 embedding 绑定（V2.15.0）后不同库可配不同门槛。
     */
    private Double citationGate;

    // ==================== V2.11.0 P2：R3 工具权限策略 ====================

    /**
     * R3/T3.1 工具白名单：null/空 = 不额外限制（沿用 definition.toolIds 既有语义）；
     * 非空 = 仅列表内工具可见可执行（与 toolIds 取交集）。
     */
    private java.util.List<String> allowedTools;

    /**
     * R3/T3.2 沙箱路径白名单（glob 语法，deny 优先）：
     * null/空 = 不限制；非空 = 工具调用参数中的路径必须命中任一规则。
     */
    private java.util.List<String> sandboxPathAllowlist;

    /**
     * R3/T3.2 沙箱路径黑名单（glob 语法，deny 优先）：
     * null/空 = 不限制；非空 = 命中任一规则即拒绝执行。
     */
    private java.util.List<String> sandboxPathDenylist;

    /**
     * R3/T3.3 审批策略：all=全部审批 / dangerous=仅高危(写操作)工具审批 / none=免审批；
     * null = 沿用既有 requireApproval 语义（含 DANGEROUS 无条件审批的管理员兜底）。
     */
    private String approvalPolicy;

    // ==================== V2.0.0 R1 多 Agent 主从编排 ====================

    /** 角色：未设置=普通 Agent；master=可派发子 Agent */
    private String role;

    /** master 可调度的子 Agent id 清单（null/空=未配置派发目标） */
    private java.util.List<String> allowedWorkers;

    // ==================== V2.0.0 R2 公共 Skill 库 ====================

    /**
     * 启用的公共 Skill id 清单（来自默认目录 .agents/skills 的目录名）。
     * 对话构建 system prompt 时以「提示词包」形态注入指令段；
     * 内容仅作提示词注入，不执行其中任何指令。
     */
    private java.util.List<String> skillIds;
}
