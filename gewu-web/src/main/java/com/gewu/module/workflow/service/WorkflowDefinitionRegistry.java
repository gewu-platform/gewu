package com.gewu.module.workflow.service;

import com.gewu.module.workflow.engine.WorkflowGraph;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 工作流定义注册中心（V2.9.0 R2 最小落地形态）。
 *
 * <p>定义以 JSON 文件存放于 {@code database/workflows/}（id = 文件名去扩展名），
 * 与 Flyway 的 filesystem 约定一致（相对仓库根目录启动，可用
 * {@code gewu.workflow.definitions-dir} 覆盖为绝对路径）。
 * 每次调用重新扫描（定义文件量小，避免引入缓存失效复杂度）；
 * 工作流产品化（画布 + DB 存储）待 R2 spike 结论后再定（见 V2.9.0 PLAN 边界）。</p>
 */
@Slf4j
@Service
public class WorkflowDefinitionRegistry {

    @Value("${gewu.workflow.definitions-dir:database/workflows}")
    private String definitionsDir;

    private final Map<String, WorkflowGraph> cache = new LinkedHashMap<>();

    @PostConstruct
    void loadAll() {
        cache.clear();
        Path dir = Paths.get(definitionsDir);
        if (!Files.isDirectory(dir)) {
            log.info("[R2] 工作流定义目录不存在（跳过加载）：{}", dir.toAbsolutePath());
            return;
        }
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .forEach(this::loadOne);
        } catch (IOException e) {
            log.warn("[R2] 工作流定义目录扫描失败：{}", e.getMessage());
        }
        log.info("[R2] 工作流定义已加载 {} 个（{}）", cache.size(), dir.toAbsolutePath());
    }

    private void loadOne(Path file) {
        String id = file.getFileName().toString().replaceAll("\\.json$", "");
        try {
            WorkflowGraph graph = WorkflowGraph.fromJson(
                    Files.readString(file, StandardCharsets.UTF_8));
            cache.put(graph.getId(), graph);
        } catch (Exception e) {
            log.warn("[R2] 工作流定义 [{}] 加载失败（跳过）：{}", id, e.getMessage());
        }
    }

    /** 全量定义（按文件名序） */
    public List<WorkflowGraph> list() {
        loadAll();
        return List.copyOf(cache.values());
    }

    /** 按 ID 取定义，不存在返回 null */
    public WorkflowGraph get(String id) {
        loadAll();
        return cache.get(id);
    }
}
