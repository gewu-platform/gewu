package com.gewu.infrastructure.security;

import com.gewu.common.R;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * V2.22.0 TB4：安全异常 → HTTP 状态的显式映射。
 *
 * <p>背景：R-B 权限点化后，ADMIN 端点从 SecurityConfig URL 前缀过滤（拒绝发生在
 * 过滤器层，ExceptionTranslationFilter 直接 403）改为方法级 @PreAuthorize（拒绝发生在
 * DispatcherServlet 内）。若不显式映射，AccessDeniedException 会落入全局兜底
 * {@code @ExceptionHandler(Exception.class)} 而降级为 500——本 advice 恢复 403 语义，
 * 是 TB4 越权矩阵（9 控制器 Authz 切片测试）的行为安全网。</p>
 */
@RestControllerAdvice
public class SecurityExceptionHandlerAdvice {

    /** 方法安全拒绝（@PreAuthorize/@PostAuthorize）→ 403，不落 500 兜底 */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<R<Void>> handleAccessDenied(AccessDeniedException e) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(R.error(403, e.getMessage() == null ? "无权限访问" : e.getMessage()));
    }
}
