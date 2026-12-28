package com.gewu.module.setting.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.gewu.common.mybatis.JsonbTypeHandler;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 模型条目（V3.0.0 R1 T1.0）：从 llm_provider 拆出，1:N。
 * 定价/能力/健康度模型维度管理；llm_provider 瘦身为供应商凭据。
 */
@Data
@TableName(value = "llm_model", autoResultMap = true)
public class LlmModel implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属供应商（llm_provider.id） */
    private Long providerId;

    /** 供应商侧模型 id（ep-xxx / glm-5.3-flash）——端点 ID 可换模型，定价兜底走前缀匹配 */
    private String modelRef;

    /** 展示名 */
    private String displayName;

    /** 唯一别名（可空） */
    private String alias;

    /** 用途：chat/embedding/rerank */
    private String mode;

    /**
     * 能力数组（jsonb）：text/image/audio/video/tool_call/reasoning
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String capabilities;

    /** 上下文窗口（tokens） */
    private Integer contextWindow;

    /** 最大输出（tokens） */
    private Integer maxOutput;

    /** 参数量（B） */
    private BigDecimal paramsB;

    /**
     * 当前生效定价快照（jsonb {input,output,cached_input} 元/1M tokens）；
     * 调价历史在 model_pricing（审计按当时价）
     */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String pricing;

    /** active/deprecated/disabled */
    private String status;

    /** manual/catalog/api_discover/scan */
    private String source;

    /** 健康度（jsonb {last_ok_at,last_fail_at,consecutive_fails}） */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String health;

    /** 有序回退 llm_model.id 数组（jsonb） */
    @TableField(typeHandler = JsonbTypeHandler.class)
    private String fallbackModelIds;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
