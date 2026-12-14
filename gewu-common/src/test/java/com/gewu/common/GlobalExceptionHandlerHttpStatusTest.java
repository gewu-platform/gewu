package com.gewu.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.*;

/**
 * P1/mid-05 回归测试：全局异常处理器按异常映射真实 HTTP 状态码。
 *
 * <p>历史问题：全部异常返回 200 + body code——网关/监控/重试/前端拦截器
 * 无法按状态码处理，前端 {@code response.status === 401} 判断永不触发。</p>
 */
class GlobalExceptionHandlerHttpStatusTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("401/403/404/429 业务 code 直传 HTTP 状态码")
    void businessCodesPassThrough() {
        int[] codes = {401, 403, 404, 429};
        for (int code : codes) {
            ResponseEntity<R<Void>> resp = handler.handleBizException(
                    new BizException(code, "test-" + code));
            assertEquals(code, resp.getStatusCode().value(), "code=" + code);
            assertNotNull(resp.getBody());
            assertEquals(code, resp.getBody().getCode());
        }
    }

    @Test
    @DisplayName("非法业务 code 回落 500（不产生非法状态码）")
    void illegalCodeFallsBackTo500() {
        int[] codes = {0, -1, 99, 600, 9999};
        for (int code : codes) {
            ResponseEntity<R<Void>> resp = handler.handleBizException(
                    new BizException(code, "test-" + code));
            assertEquals(500, resp.getStatusCode().value(), "code=" + code);
        }
    }

    @Test
    @DisplayName("2xx code 不应由异常路径产生——防御性回落 500")
    void successCodeFallsBackTo500() {
        int[] codes = {200, 204, 299};
        for (int code : codes) {
            ResponseEntity<R<Void>> resp = handler.handleBizException(
                    new BizException(code, "test-" + code));
            assertEquals(500, resp.getStatusCode().value(), "code=" + code);
        }
    }

    @Test
    @DisplayName("4xx/5xx 合法状态码直传（非特殊枚举）")
    void otherLegalCodesPassThrough() {
        int[] codes = {400, 409, 422, 503};
        for (int code : codes) {
            ResponseEntity<R<Void>> resp = handler.handleBizException(
                    new BizException(code, "test-" + code));
            assertEquals(code, resp.getStatusCode().value(), "code=" + code);
        }
    }

    @Test
    @DisplayName("参数校验异常返回 400")
    void illegalArgumentReturns400() {
        ResponseEntity<R<Void>> resp = handler.handleIllegalArgument(
                new IllegalArgumentException("bad param"));
        assertEquals(HttpStatus.BAD_REQUEST.value(), resp.getStatusCode().value());
        assertEquals(400, resp.getBody().getCode());
    }

    @Test
    @DisplayName("未捕获异常返回 500 且不泄露内部信息")
    void uncaughtReturns500() {
        ResponseEntity<R<Void>> resp = handler.handleException(
                new RuntimeException("internal detail with password=hunter2"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR.value(), resp.getStatusCode().value());
        assertFalse(resp.getBody().getMessage().contains("hunter2"), "不得泄露内部异常信息");
    }
}
