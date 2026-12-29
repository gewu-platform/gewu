package com.gewu.module.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.gewu.module.agent.entity.AgentGrant;
import com.gewu.module.agent.mapper.AgentGrantMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * V3.0.0 R9 T9.4：Agent 执行闸门（单测友好——无 Spring 依赖，纯查库判定）。
 *
 * <p>判定查库不信任缓存/JWT（T9.3）。USER 型按 username 匹配 granted；
 * ROLE 型（TENANT_ADMIN）命中 granted 角色授权也算通过。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentGrantGate {

    private final AgentGrantMapper grantMapper;

    /** 定义是否受限（agent_definition.requires_authorization=1 由调用方查 DB 传入） */
    public boolean restricted(Integer requiresAuthorization) {
        return Integer.valueOf(1).equals(requiresAuthorization);
    }

    /**
     * 授权判定：GRANTED / PENDING / NONE。
     * USER 型 granted → GRANTED；pending → PENDING；ROLE 型 TENANT_ADMIN granted → GRANTED。
     */
    public GrantState stateOf(String agentId, String username) {
        List<AgentGrant> rows = grantMapper.selectList(new LambdaQueryWrapper<AgentGrant>()
                .eq(AgentGrant::getAgentId, agentId)
                .eq(AgentGrant::getSubjectType, "USER")
                .eq(AgentGrant::getSubjectId, username)
                .orderByDesc(AgentGrant::getId));
        for (AgentGrant r : rows) {
            if ("granted".equals(r.getStatus())) {
                return GrantState.GRANTED;
            }
            if ("pending".equals(r.getStatus())) {
                return GrantState.PENDING;
            }
        }
        List<AgentGrant> roleRows = grantMapper.selectList(new LambdaQueryWrapper<AgentGrant>()
                .eq(AgentGrant::getAgentId, agentId)
                .eq(AgentGrant::getSubjectType, "ROLE")
                .eq(AgentGrant::getSubjectId, "TENANT_ADMIN")
                .eq(AgentGrant::getStatus, "granted"));
        return roleRows.isEmpty() ? GrantState.NONE : GrantState.GRANTED;
    }

    public enum GrantState { GRANTED, PENDING, NONE }
}
