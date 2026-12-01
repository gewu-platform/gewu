package com.gewu.module.evals.service;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * V2.12.0 R1 T1.2：评测资源路径定位。
 *
 * <p>评测集/基线随仓维护在 database/evals/ 下；进程工作目录可能是仓库根（服务运行）、
 * gewu-web/（mvn test）或容器 /app。约定：从工作目录逐级向上找第一个存在
 * database/evals 的祖先目录；GEWU_EVALS_* 环境变量可显式覆盖。</p>
 */
public final class EvalPaths {

    private EvalPaths() {
    }

    /**
     * 定位随仓维护的文件/目录（相对 database/evals 的子路径，如 "cases" 或 "baseline.json"）。
     * 用户提供绝对路径或非空相对路径时原样使用（不向上查找）。
     */
    public static Path locate(String subPath, String override) {
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        Path base = Path.of("").toAbsolutePath();
        while (base != null) {
            Path candidate = base.resolve("database").resolve("evals");
            if (Files.isDirectory(candidate)) {
                return candidate.resolve(subPath);
            }
            base = base.getParent();
        }
        throw new IllegalStateException("未找到 database/evals 目录（从 "
                + Path.of("").toAbsolutePath() + " 逐级向上）。"
                + "请确认评测资源随仓存在，或用 GEWU_EVALS_* 环境变量显式指定路径。");
    }
}
