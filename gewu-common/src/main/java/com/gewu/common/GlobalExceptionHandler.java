package com.gewu.common;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;

/**
 * 全局异常处理器
 * 捕获并处理所有未处理的异常，统一返回 R 格式
 *
 * <p>P1/mid-05：按异常映射<b>真实 HTTP 状态码</b>（此前全部 200 + body code——网关/监控/
 * 重试/前端拦截器无法按状态码处理，前端 `response.status===401` 判断永不触发）。
 * body 仍是 R 结构（code/message/data），前端既有按 body.code 分支的逻辑不受影响；
 * 新增按 HTTP 状态码处理的调用方（拦截器/网关）自此可用。</p>
 *
 * @author Matilda
 * @since 2026-10-16
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 业务异常：code 即 HTTP 状态码语义（401/403/404/429/4xx/5xx 均直传）。
     * 兼容历史：code 落在 200-299 或未知值时回落 500（不产生非法状态码）。
     */
    @ExceptionHandler(BizException.class)
    public ResponseEntity<R<Void>> handleBizException(BizException e) {
        log.warn("业务异常：code={}, message={}", e.getCode(), e.getMessage());
        return ResponseEntity.status(toHttpStatus(e.getCode()))
                .body(R.error(e.getCode(), e.getMessage()));
    }

    /**
     * 处理参数校验异常
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<R<Void>> handleIllegalArgument(IllegalArgumentException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(R.error(400, e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<R<Void>> handleValidationException(MethodArgumentNotValidException e) {
        StringBuilder errorMsg = new StringBuilder("参数校验失败：");
        e.getBindingResult().getFieldErrors().forEach(error ->
                errorMsg.append(error.getField())
                        .append("(")
                        .append(error.getDefaultMessage())
                        .append(") "));
        log.warn("参数校验异常：{}", errorMsg);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(R.error(ErrorCode.BAD_REQUEST.getCode(), errorMsg.toString()));
    }

    /**
     * 处理缺少请求参数异常
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<R<Void>> handleMissingParameterException(MissingServletRequestParameterException e) {
        log.warn("缺少请求参数：{}", e.getParameterName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(R.error(ErrorCode.PARAMETER_MISSING.getCode(),
                        "缺少请求参数：" + e.getParameterName()));
    }

    /**
     * 处理 404
     */
    @ExceptionHandler(NoHandlerFoundException.class)
    public ResponseEntity<R<Void>> handleNotFoundException(NoHandlerFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(R.error(ErrorCode.NOT_FOUND.getCode(), "接口不存在：" + e.getRequestURL()));
    }

    /**
     * 处理其他未捕获异常
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<R<Void>> handleException(Exception e) {
        log.error("系统异常：", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(R.error(ErrorCode.INTERNAL_ERROR.getCode(),
                        "系统内部错误，请稍后重试"));
    }

    /** 业务 code → HTTP 状态码（非法值回落 500） */
    private HttpStatus toHttpStatus(int code) {
        try {
            HttpStatus status = HttpStatus.valueOf(code);
            // 2xx 不应由异常路径产生（防御）；其余合法值直传
            if (status.is2xxSuccessful()) {
                return HttpStatus.INTERNAL_SERVER_ERROR;
            }
            return status;
        } catch (IllegalArgumentException e) {
            return HttpStatus.INTERNAL_SERVER_ERROR;
        }
    }
}
