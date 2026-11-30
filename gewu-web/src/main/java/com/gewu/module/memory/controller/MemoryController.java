package com.gewu.module.memory.controller;

import com.gewu.common.R;
import com.gewu.module.memory.dto.MemoryEntryRequest;
import com.gewu.module.memory.entity.MemoryEntry;
import com.gewu.module.memory.service.MemoryService;
import com.gewu.module.monitor.service.UsageQuotaService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * V2.11.0 R4 T4.4 API 先行：长期记忆管理端点（管理 UI 随后续前端批次）
 *
 * <p>全部端点要求认证，且严格限定认证用户本人维度（userId 从 SecurityContext 解析，
 * 不信任请求体传参）。自动沉淀（source=auto）本批次未实现，创建端点固定 source=manual。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/memory")
@RequiredArgsConstructor
public class MemoryController {

    private final MemoryService memoryService;
    private final UsageQuotaService usageQuotaService;

    /** 手动新增一条记忆；返回条目（embeddingStatus=pending，后台异步重算） */
    @PostMapping("/entries")
    public R<MemoryEntry> create(@RequestBody MemoryEntryRequest request) {
        Long userId = currentUserId();
        if (userId == null) {
            return R.error(401, "未登录");
        }
        try {
            MemoryEntry entry = memoryService.create(userId, request.getContent(),
                    request.getCategory(), "manual", request.getAgentId(), request.getSessionId());
            return R.success(entry);
        } catch (IllegalArgumentException e) {
            return R.error(400, e.getMessage());
        }
    }

    /** 本人记忆列表（category/enabled 可选过滤） */
    @GetMapping("/entries")
    public R<List<MemoryEntry>> list(@RequestParam(required = false) String category,
                                     @RequestParam(required = false) Boolean enabled) {
        Long userId = currentUserId();
        if (userId == null) {
            return R.error(401, "未登录");
        }
        return R.success(memoryService.list(userId, category, enabled));
    }

    /** 删除本人记忆（非本人 id 返回 404） */
    @DeleteMapping("/entries/{id}")
    public R<Void> delete(@PathVariable Long id) {
        Long userId = currentUserId();
        if (userId == null) {
            return R.error(401, "未登录");
        }
        if (!memoryService.delete(userId, id)) {
            return R.error(404, "记忆条目不存在");
        }
        log.info("[R4] 记忆删除：userId={}, id={}", userId, id);
        return R.success();
    }

    private Long currentUserId() {
        return usageQuotaService.resolveCurrentUserId();
    }
}
