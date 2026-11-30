package com.gewu.module.agent.sandbox;

import com.gewu.module.agent.definition.AgentConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V2.11.0 R3/T3.2：沙箱路径规则（glob、deny 优先、null 不限制）。
 */
class SandboxPathGuardTest {

    private SandboxPathGuard guard;

    @BeforeEach
    void setUp() {
        guard = new SandboxPathGuard();
    }

    @Test
    void 黑名单优先于白名单_命中即拒绝() {
        AgentConfig config = AgentConfig.builder()
                .sandboxPathAllowlist(List.of("**"))
                .sandboxPathDenylist(List.of("/etc/**", "D:/private/**"))
                .build();

        String violation = guard.check(config, "read_file", "{\"path\":\"/etc/passwd\"}");

        assertThat(violation).isNotNull().contains("黑名单");
    }

    @Test
    void 白名单未命中_拒绝执行() {
        AgentConfig config = AgentConfig.builder()
                .sandboxPathAllowlist(List.of("/data/**"))
                .build();

        assertThat(guard.check(config, "read_file", "{\"filePath\":\"/tmp/a.txt\"}"))
                .isNotNull().contains("白名单");
        assertThat(guard.check(config, "read_file", "{\"filePath\":\"/data/a.txt\"}"))
                .isNull();
    }

    @Test
    void 白名单要求每条路径都命中_阻断多余参数绕过() {
        AgentConfig config = AgentConfig.builder()
                .sandboxPathAllowlist(List.of("/data/**"))
                .build();

        assertThat(guard.check(config, "copy_file",
                "{\"source\":\"/data/a.txt\",\"target\":\"/tmp/b.txt\"}"))
                .isNotNull().contains("/tmp/b.txt");
    }

    @Test
    void 规则为空_保持旧行为不限制() {
        assertThat(guard.check(AgentConfig.builder().build(), "read_file", "{\"path\":\"/etc/passwd\"}"))
                .isNull();
        assertThat(guard.check(null, "read_file", "{\"path\":\"/etc/passwd\"}")).isNull();
    }

    @Test
    void Windows反斜杠路径_统一分隔符后仍命中glob() {
        AgentConfig config = AgentConfig.builder()
                .sandboxPathDenylist(List.of("**/secret.txt"))
                .build();

        assertThat(guard.check(config, "read_file", "{\"path\":\"D:\\\\work\\\\secret.txt\"}"))
                .isNotNull().contains("黑名单");
    }

    @Test
    void 非JSON或非路径参数_放行不误伤() {
        AgentConfig config = AgentConfig.builder()
                .sandboxPathDenylist(List.of("**"))
                .build();

        assertThat(guard.check(config, "calculator", "{\"expression\":\"1+1\"}")).isNull();
        assertThat(guard.check(config, "search", "{\"query\":\"https://example.com/a\"}")).isNull();
    }
}
