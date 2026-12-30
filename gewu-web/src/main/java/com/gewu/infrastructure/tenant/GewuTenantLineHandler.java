package com.gewu.infrastructure.tenant;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;

import java.util.Set;

/**
 * V3.0.0 R2 T2.4：租户过滤统一拦截层的 TenantLineHandler 实现。
 *
 * <p>设计（对齐 PLAN T2.4「租户过滤收敛到统一数据访问拦截层」）：</p>
 * <ul>
 *   <li>只有<b>白名单表</b>（显式声明有 tenant_id 列且已接入租户上下文）才追加 {@code AND tenant_id = ?}；</li>
 *   <li>上下文未设置（{@link TenantContext#isSet()} false——后台任务/未接入链路）→ 全部旁路，行为零改变；</li>
 *   <li>白名单默认空 → 本期为「基础设施就位、逐表启用」形态，R3 资源归属横向展开时把表名加入即可。</li>
 * </ul>
 */
public class GewuTenantLineHandler implements TenantLineHandler {

    /**
     * 已接入租户过滤的表（V108 T3.1 资源挂租户）——租户内共享、租户间严格隔离（T3.2）。
     * 存量数据均回填 tenant_id=1；上下文未设（平台管理员/后台任务）旁路。
     */
    private static final Set<String> TENANT_TABLES = Set.of(
            "sys_user",
            "agent_definition",
            "knowledge_document",
            "knowledge_library",
            "document_chunk",
            "workflow_definition",
            "memory_entry",
            "schedule",
            "llm_provider",
            "chat_session",
            // R10/TR2+TR3：Bot 触发器与消息收件箱（租户行）
            "bot_trigger",
            "agent_message_inbox");

    @Override
    public Expression getTenantId() {
        return new LongValue(TenantContext.getOrDefault());
    }

    @Override
    public String getTenantIdColumn() {
        return "tenant_id";
    }

    @Override
    public boolean ignoreTable(String tableName) {
        if (!TenantContext.isSet()) {
            return true; // 上下文未设置：旁路（零改变）
        }
        if (tableName == null) {
            return true;
        }
        String normalized = tableName.replace("\"", "").toLowerCase();
        return !TENANT_TABLES.contains(normalized);
    }
}
