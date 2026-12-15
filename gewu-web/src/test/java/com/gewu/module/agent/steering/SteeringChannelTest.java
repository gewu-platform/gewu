package com.gewu.module.agent.steering;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V2.17.x/M-7：steering 通道单元测试（会话进行中 run 的注入队列语义）。
 */
class SteeringChannelTest {

    @Test
    @DisplayName("无进行中 run：steer 返回 false（调用方走正常新 run）")
    void steerWithoutInFlightReturnsFalse() {
        SteeringChannel ch = new SteeringChannel();
        assertFalse(ch.steer("s-1", "消息", 7L));
        assertFalse(ch.hasInFlight("s-1"));
    }

    @Test
    @DisplayName("markInFlight 后 steer 入队，drain 取走全部并清空")
    void steerAndDrain() {
        SteeringChannel ch = new SteeringChannel();
        ch.markInFlight("s-1");
        assertTrue(ch.steer("s-1", "先查A", 7L));
        assertTrue(ch.steer("s-1", "再查B", 7L));

        List<SteeringChannel.SteeredMessage> drained = ch.drain("s-1");
        assertEquals(2, drained.size());
        assertEquals("先查A", drained.get(0).content());
        assertEquals("再查B", drained.get(1).content());
        assertEquals(7L, drained.get(0).userId());
        // drain 后清空
        assertTrue(ch.drain("s-1").isEmpty());
    }

    @Test
    @DisplayName("markDone：通道关闭，残留队列清空，steer 恢复 false")
    void markDoneClosesAndClears() {
        SteeringChannel ch = new SteeringChannel();
        ch.markInFlight("s-1");
        ch.steer("s-1", "残留消息", 7L);

        ch.markDone("s-1");

        assertFalse(ch.hasInFlight("s-1"));
        assertFalse(ch.steer("s-1", "新消息", 7L));
        assertTrue(ch.drain("s-1").isEmpty());
    }

    @Test
    @DisplayName("多会话队列隔离")
    void sessionsAreIsolated() {
        SteeringChannel ch = new SteeringChannel();
        ch.markInFlight("s-1");
        ch.markInFlight("s-2");
        ch.steer("s-1", "给s1", 1L);

        assertTrue(ch.drain("s-2").isEmpty(), "s2 不应收到 s1 的注入");
        assertEquals(1, ch.drain("s-1").size());
    }

    @Test
    @DisplayName("null 会话防御")
    void nullSessionDefensive() {
        SteeringChannel ch = new SteeringChannel();
        assertFalse(ch.steer(null, "x", 1L));
        assertFalse(ch.hasInFlight(null));
        assertTrue(ch.drain(null).isEmpty());
        assertDoesNotThrow(() -> ch.markInFlight(null));
        assertDoesNotThrow(() -> ch.markDone(null));
    }
}
