package com.gewu.module.evals.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V2.12.0 R1 T1.3：基线快照存储（database/evals/baseline.json，随仓维护）。
 *
 * <p>结构：paths 字段按检索路径分层（vector / bm25-only）各存一份指标快照，
 * 门禁只与同层基线比对。基线更新必须显式触发（--update-baseline / updateBaseline=true），
 * 防止「顺手刷基线」。</p>
 */
@Slf4j
public class BaselineStore {

    /** 检索路径分层常量：向量路可用（全路径） */
    public static final String PATH_VECTOR = "vector";
    /** 检索路径分层常量：向量路降级，仅 BM25 */
    public static final String PATH_BM25_ONLY = "bm25-only";
    /** 检索路径分层常量：两路都不可用（评测环境异常，视为门禁失败前置） */
    public static final String PATH_UNAVAILABLE = "unavailable";

    private final Path baselineFile;
    private final ObjectMapper mapper = new ObjectMapper();

    public BaselineStore(Path baselineFile) {
        this.baselineFile = baselineFile;
    }

    /** 单层基线条目 */
    public record PathBaseline(String recordedAt, int totalCases, double recallAt4, double mrr) {
    }

    /**
     * 读取某一路径层的基线；文件不存在或该层无条目返回 null（门禁按「无基线」处理，不判失败）。
     */
    public PathBaseline load(String pathMode) throws IOException {
        if (!Files.isRegularFile(baselineFile)) {
            return null;
        }
        JsonNode root = mapper.readTree(baselineFile.toFile());
        JsonNode entry = root.path("paths").path(pathMode);
        if (!entry.isObject() || entry.path("recallAt4").isMissingNode()) {
            return null;
        }
        return new PathBaseline(
                entry.path("recordedAt").asText(null),
                entry.path("totalCases").asInt(0),
                entry.path("recallAt4").asDouble(0),
                entry.path("mrr").asDouble(0));
    }

    /** 全部路径层条目（报告/排查用） */
    public Map<String, PathBaseline> loadAll() throws IOException {
        Map<String, PathBaseline> all = new LinkedHashMap<>();
        if (!Files.isRegularFile(baselineFile)) {
            return all;
        }
        JsonNode paths = mapper.readTree(baselineFile.toFile()).path("paths");
        Iterator<String> it = paths.fieldNames();
        while (it.hasNext()) {
            String mode = it.next();
            JsonNode e = paths.path(mode);
            if (e.isObject() && e.path("recallAt4").isNumber()) {
                all.put(mode, new PathBaseline(e.path("recordedAt").asText(null),
                        e.path("totalCases").asInt(0), e.path("recallAt4").asDouble(0),
                        e.path("mrr").asDouble(0)));
            }
        }
        return all;
    }

    /**
     * 写入/覆盖某一路径层的基线（保留其他层）。
     * 仅允许显式 update-baseline 流程调用。
     */
    public synchronized void update(String pathMode, int totalCases, double recallAt4, double mrr)
            throws IOException {
        ObjectNode root;
        if (Files.isRegularFile(baselineFile)) {
            root = (ObjectNode) mapper.readTree(baselineFile.toFile());
        } else {
            root = mapper.createObjectNode();
            root.put("version", 1);
            root.put("comment", "检索质量基线快照（V2.12.0 R1 T1.3）；按 pathMode 分层，仅显式更新");
        }
        ObjectNode paths = root.has("paths") && root.get("paths").isObject()
                ? (ObjectNode) root.get("paths")
                : root.putObject("paths");
        ObjectNode entry = paths.putObject(pathMode);
        entry.put("recordedAt", OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        entry.put("totalCases", totalCases);
        entry.put("recallAt4", recallAt4);
        entry.put("mrr", mrr);

        if (baselineFile.getParent() != null) {
            Files.createDirectories(baselineFile.getParent());
        }
        mapper.writerWithDefaultPrettyPrinter().writeValue(baselineFile.toFile(), root);
        log.info("[evals] 基线已更新 pathMode={} recallAt4={} mrr={} file={}",
                pathMode, recallAt4, mrr, baselineFile);
    }
}
