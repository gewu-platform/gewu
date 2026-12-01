package com.gewu.module.agent.gateway;

import lombok.Builder;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工具执行权限网关
 *
 * 设计原则：
 * - Agent 级策略优先：requireApproval 页面可配（true=全部审批 / false=免审批 / null=继承默认）
 * - 默认放行：只读工具（calculator/datetime/timezone）
 * - 敏感拦截：外部调用工具（search/自定义 HTTP 工具）
 * - 安全兜底：未知工具默认需要审批
 *
 * 审批流程：
 * 1. Agent 调用工具 → gateway.check() 拦截
 * 2. 需审批 → APPROVAL_REQUIRED + 审批请求入队（SSE 事件推给前端弹窗）
 * 3. 前端确认/拒绝 → /approval/approve、/approval/reject（P8b：仅管理员角色可操作）
 */
@Slf4j
public class ToolApprovalGateway {

    public enum ApprovalStatus {
        /** 自动放行（无需审批） */
        AUTO_APPROVED,
        /** 已审批通过 */
        APPROVED,
        /** 需要用户审批 */
        APPROVAL_REQUIRED,
        /** 审批被拒绝 */
        REJECTED,
        /** V2.12.0 R5/T5.2：无人值守自动跳过（调度触发链路 unattended=true 时，
         * 原判定为 APPROVAL_REQUIRED 的审批类工具直接跳过并留档，绝不挂死；
         * 手动链路不产生本状态） */
        UNATTENDED_SKIPPED
    }

    @Data
    @Builder
    public static class ApprovalRequest {
        private String toolCallId;
        private String toolName;
        private String toolDescription;
        private Map<String, Object> params;
        private String agentId;
        private String sessionId;
    }

    @Data
    @Builder
    public static class ApprovalResult {
        private ApprovalStatus status;
        private String message;
        private ApprovalRequest request;
    }

    /** 需要审批的工具名（精确匹配） */
    private static final List<String> APPROVAL_REQUIRED_TOOLS = List.of("search");

    /** 自动放行的工具名（只读；agent_dispatch/_batch 为 master 专属派发工具，allowedWorkers 约束 + worker 免审批，语义与单发一致） */
    private static final List<String> AUTO_APPROVED_TOOLS = List.of("calculator", "datetime", "timezone", "agent_dispatch", "agent_dispatch_batch");

    /** 待审批队列：toolCallId → ApprovalRequest */
    private final Map<String, ApprovalRequest> pendingApprovals = new ConcurrentHashMap<>();

    /** 已审批记录：toolCallId → true */
    private final Map<String, Boolean> approvedCache = new ConcurrentHashMap<>();

    /**
     * V2.1.0 B1/T1.3：风险分级来源（DANGEROUS 级无条件需审批）。
     * 注意：本网关由 AgentService 直接 new（非 Spring Bean），@Autowired 不生效，
     * 必须由调用方显式 setRiskSource 注入。
     */
    private com.gewu.module.agent.tools.ToolRegistry riskSource;

    /** 显式注入风险分级来源（new 出本网关后必须调用） */
    public void setRiskSource(com.gewu.module.agent.tools.ToolRegistry registry) {
        this.riskSource = registry;
    }

    /**
     * 检查工具调用是否需要审批（兼容旧调用：不传 Agent 策略，走工具级默认）
     */
    public ApprovalResult check(String toolCallId, String toolName, String toolDescription,
                                Map<String, Object> params, String agentId, String sessionId) {
        return check(toolCallId, toolName, toolDescription, params, agentId, sessionId, null);
    }

    /**
     * 检查工具调用是否需要审批（P8b 审批管控：支持 Agent 级策略覆盖）
     *
     * 判定优先级：
     * 1. Agent 级 requireApproval（页面可配：true=全部需审批 / false=免审批）
     * 2. 工具级默认（search 需审批，只读工具放行）
     * 3. 未知工具安全兜底拦截
     */
    public ApprovalResult check(String toolCallId, String toolName, String toolDescription,
                                Map<String, Object> params, String agentId, String sessionId,
                                Boolean agentRequireApproval) {
        return check(toolCallId, toolName, toolDescription, params, agentId, sessionId,
                agentRequireApproval, null);
    }

    /**
     * V2.11.0 R3/T3.3：审批策略细化（优先级高于 requireApproval）。
     *
     * <ul>
     *   <li>{@code all}——所有工具调用审批</li>
     *   <li>{@code dangerous}——仅 DANGEROUS 风险级（写操作）或未登记风险级的工具审批</li>
     *   <li>{@code none}——全部免审批（管理员审批队列/审批端点保留不变）</li>
     *   <li>{@code null}——沿用既有 requireApproval + DANGEROUS 管理员兜底语义</li>
     * </ul>
     */
    public ApprovalResult check(String toolCallId, String toolName, String toolDescription,
                                Map<String, Object> params, String agentId, String sessionId,
                                Boolean agentRequireApproval, String approvalPolicy) {
        return check(toolCallId, toolName, toolDescription, params, agentId, sessionId,
                agentRequireApproval, approvalPolicy, false);
    }

    /**
     * V2.12.0 R5/T5.2：无人值守审批策略——unattended=true（仅调度触发链路）时，
     * 原判定为 APPROVAL_REQUIRED 的审批类工具直接转为 {@link ApprovalStatus#UNATTENDED_SKIPPED}
     * 并撤销已入队的审批请求（无人可批，挂死即事故）；其余状态原样返回。
     * unattended=false 时行为与既有 8 参重载完全一致（手动 chat 链路审批语义零改变）。
     */
    public ApprovalResult check(String toolCallId, String toolName, String toolDescription,
                                Map<String, Object> params, String agentId, String sessionId,
                                Boolean agentRequireApproval, String approvalPolicy, boolean unattended) {
        ApprovalResult result = doCheck(toolCallId, toolName, toolDescription, params,
                agentId, sessionId, agentRequireApproval, approvalPolicy);
        if (unattended && result.getStatus() == ApprovalStatus.APPROVAL_REQUIRED) {
            // 撤销已入队的待审批请求：无人值守链路不允许产生挂起项
            pendingApprovals.remove(toolCallId);
            log.warn("[ApprovalGateway] 无人值守自动跳过：tool={}, toolCallId={}, 原判定: {}",
                    toolName, toolCallId, result.getMessage());
            return ApprovalResult.builder()
                    .status(ApprovalStatus.UNATTENDED_SKIPPED)
                    .message("无人值守：调度触发链路无人可审批，工具自动跳过并留档（原判定: "
                            + result.getMessage() + "）")
                    .request(result.getRequest())
                    .build();
        }
        return result;
    }

    /** 既有核心判定（策略细化 + 风险分级 + Agent 策略 + 工具级默认，V2.11.0 语义） */
    private ApprovalResult doCheck(String toolCallId, String toolName, String toolDescription,
                                   Map<String, Object> params, String agentId, String sessionId,
                                   Boolean agentRequireApproval, String approvalPolicy) {
        // 1. 已审批放行
        if (approvedCache.remove(toolCallId) != null) {
            return ApprovalResult.builder()
                    .status(ApprovalStatus.APPROVED)
                    .message("已审批通过")
                    .build();
        }

        ApprovalRequest request = ApprovalRequest.builder()
                .toolCallId(toolCallId)
                .toolName(toolName)
                .toolDescription(toolDescription)
                .params(params)
                .agentId(agentId)
                .sessionId(sessionId)
                .build();

        // 2. V2.11.0 R3/T3.3：新审批策略优先；未知策略值回落旧语义（不因配置 typo 改变默认行为）
        if (approvalPolicy != null && !approvalPolicy.isBlank()) {
            String policy = approvalPolicy.trim().toLowerCase(java.util.Locale.ROOT);
            boolean needApproval;
            String reason;
            switch (policy) {
                case "all" -> {
                    needApproval = true;
                    reason = "Agent 审批策略 all：全部工具调用需审批";
                }
                case "dangerous" -> {
                    // 风险分级来源存在时按 ToolRisk 判定；未登记的工具按写操作高危归类（安全兜底）
                    needApproval = riskSource == null || !riskSource.has(toolName)
                            || riskSource.getRisk(toolName)
                            == com.gewu.module.agent.tools.ToolRisk.DANGEROUS;
                    reason = "Agent 审批策略 dangerous：高危/未分级工具需审批";
                }
                case "none" -> {
                    needApproval = false;
                    reason = "Agent 审批策略 none：免审批（管理员审批通道保留）";
                }
                default -> {
                    log.warn("[ApprovalGateway] 未知审批策略 '{}'，回落既有 requireApproval 语义", approvalPolicy);
                    return checkLegacy(toolCallId, toolName, request, agentRequireApproval);
                }
            }
            if (needApproval) {
                pendingApprovals.put(toolCallId, request);
                log.info("[ApprovalGateway] 需要审批：tool={}, toolCallId={}, 原因={}", toolName, toolCallId, reason);
                return ApprovalResult.builder()
                        .status(ApprovalStatus.APPROVAL_REQUIRED).message("需要审批: " + reason)
                        .request(request).build();
            }
            return ApprovalResult.builder()
                    .status(ApprovalStatus.AUTO_APPROVED).message("自动放行：" + reason).build();
        }

        return checkLegacy(toolCallId, toolName, request, agentRequireApproval);
    }

    /**
     * 既有审批语义（V2.11.0 前）：DANGEROUS 无条件审批（管理员兜底）→ requireApproval → 工具级默认。
     */
    private ApprovalResult checkLegacy(String toolCallId, String toolName,
                                       ApprovalRequest request, Boolean agentRequireApproval) {
        // V2.1.0 B1/T1.3：DANGEROUS 风险级无条件需审批（优先级高于工具级白名单与 Agent 策略）
        if (riskSource != null && riskSource.getRisk(toolName)
                == com.gewu.module.agent.tools.ToolRisk.DANGEROUS) {
            String desc = request.getToolDescription();
            request.setToolDescription("[高危] " + (desc == null ? toolName : desc));
            pendingApprovals.put(toolCallId, request);
            log.info("[ApprovalGateway] 需要审批：tool={}, toolCallId={}, 原因=风险级 DANGEROUS", toolName, toolCallId);
            return ApprovalResult.builder()
                    .status(ApprovalStatus.APPROVAL_REQUIRED)
                    .message("需要审批: 工具风险级为高危（DANGEROUS）")
                    .request(request)
                    .build();
        }

        // 2. Agent 级策略优先（页面可配，P8b 审批管控）
        if (agentRequireApproval != null) {
            if (agentRequireApproval) {
                pendingApprovals.put(toolCallId, request);
                log.info("[ApprovalGateway] 需要审批：tool={}, toolCallId={}, 原因=Agent 策略：全部工具需审批", toolName, toolCallId);
                return ApprovalResult.builder()
                        .status(ApprovalStatus.APPROVAL_REQUIRED)
                        .message("需要审批: Agent 策略要求全部工具调用需审批")
                        .request(request)
                        .build();
            }
            // agentRequireApproval = false：免审批（可信 Agent）
            return ApprovalResult.builder()
                    .status(ApprovalStatus.AUTO_APPROVED)
                    .message("自动放行：Agent 策略为免审批")
                    .build();
        }

        // 3. 工具级默认策略
        if (AUTO_APPROVED_TOOLS.contains(toolName)) {
            return ApprovalResult.builder()
                    .status(ApprovalStatus.AUTO_APPROVED)
                    .message("自动放行：只读工具")
                    .build();
        }

        // 4. 需要审批（search / 未知工具安全兜底）
        boolean unknown = !APPROVAL_REQUIRED_TOOLS.contains(toolName);
        pendingApprovals.put(toolCallId, request);
        String reason = unknown ? "未知工具默认拦截（安全兜底）" : "外部网络请求需审批";
        log.info("[ApprovalGateway] 需要审批：tool={}, toolCallId={}, 原因={}", toolName, toolCallId, reason);

        return ApprovalResult.builder()
                .status(ApprovalStatus.APPROVAL_REQUIRED)
                .message(String.format("需要审批: %s", reason))
                .request(request)
                .build();
    }

    /**
     * 审批通过（缓存，等待引擎下次 check 时放行）
     */
    public ApprovalResult approve(String toolCallId) {
        ApprovalRequest request = pendingApprovals.remove(toolCallId);
        if (request == null) {
            return ApprovalResult.builder()
                    .status(ApprovalStatus.REJECTED)
                    .message("审批请求不存在或已处理")
                    .build();
        }
        approvedCache.put(toolCallId, true);
        log.info("[ApprovalGateway] 审批通过：toolCallId={}", toolCallId);
        return ApprovalResult.builder()
                .status(ApprovalStatus.APPROVED)
                .message("已通过，工具可在下次调用时执行")
                .request(request)
                .build();
    }

    /**
     * 审批拒绝
     */
    public ApprovalResult reject(String toolCallId, String reason) {
        ApprovalRequest request = pendingApprovals.remove(toolCallId);
        if (request == null) {
            return ApprovalResult.builder()
                    .status(ApprovalStatus.REJECTED)
                    .message("审批请求不存在或已处理")
                    .build();
        }
        log.info("[ApprovalGateway] 审批拒绝：toolCallId={}, reason={}", toolCallId, reason);
        return ApprovalResult.builder()
                .status(ApprovalStatus.REJECTED)
                .message("已拒绝：" + (reason != null ? reason : "用户未说明"))
                .request(request)
                .build();
    }

    /**
     * 待审批列表
     */
    public Map<String, ApprovalRequest> getPendingApprovals() {
        return pendingApprovals;
    }
}
