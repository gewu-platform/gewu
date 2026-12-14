package com.gewu.module.workflow.service;

import com.gewu.module.workflow.engine.WorkflowGraph;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 工作流定义注册中心（V2.9.0 R2 最小落地形态）。
 *
 * <p>定义以 JSON 文件存放于 {@code database/workflows/}（id = 文件名去扩展名），
 * 与 Flyway 的 filesystem 约定一致（相对仓库根目录启动，可用
 * {@code gewu.workflow.definitions-dir} 覆盖为绝对路径）。</p>
 *
 * <p>P1/mid-04 重构：原实现每次 get/list 全量重扫 + LinkedHashMap 原地 clear/put——
 * 并发请求可能 ConcurrentModificationException 或读到半量快照，且热路径重复 IO。
 * 现改为：启动加载 + 每 60s 定时刷新，读写走<b>不可变快照引用</b>
 * （volatile snapshot，refresh 构建新 map 后整体替换），请求线程永远读到完整一致的视图。</p>
 */
@Slf4j
@Service
public class WorkflowDefinitionRegistry {

    @Value("${gewu.workflow.definitions-dir:database/workflows}")
    private String definitionsDir;

    /** 不可变快照（volatile 引用整体替换，copy-on-write） */
    private volatile Map<String, WorkflowGraph> snapshot = Map.of();

    @PostConstruct
    void loadOnStartup() {
        refresh();
    }

    /** P1/mid-04：定时刷新（替代每次访问重扫）；单次失败不中断调度 */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    void refresh() {
        Map<String, WorkflowGraph> next = new LinkedHashMap<>();
        Path dir = Paths.get(definitionsDir);
        if (!Files.isDirectory(dir)) {
            log.info("[R2] 工作流定义目录不存在（跳过加载）：{}", dir.toAbsolutePath());
            snapshot = Map.copyOf(next);
            return;
        }
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .forEach(p -> loadOne(p, next));
        } catch (IOException e) {
            log.warn("[R2] 工作流定义目录扫描失败（保留旧快照）：{}", e.getMessage());
            return;
        }
        snapshot = Map.copyOf(next);
        log.info("[R2] 工作流定义已加载 {} 个（{}）", next.size(), dir.toAbsolutePath());
    }

    private void loadOne(Path file, Map<String, WorkflowGraph> target) {
        String id = file.getFileName().toString().replaceAll("\\.json$", "");
        try {
            WorkflowGraph graph = WorkflowGraph.fromJson(
                    Files.readString(file, StandardCharsets.UTF_8));
            target.put(graph.getId(), graph);
        } catch (Exception e) {
            log.warn("[R2] 工作流定义 [{}] 加载失败（跳过）：{}", id, e.getMessage());
        }
    }

    /** 全量定义（按文件名序；读不可变快照，零 IO） */
    public List<WorkflowGraph> list() {
        return List.copyOf(snapshot.values());
    }

    /** 按 ID 取定义，不存在返回 null（读不可变快照，零 IO） */
    public WorkflowGraph get(String id) {
        return snapshot.get(id);
    }
}
