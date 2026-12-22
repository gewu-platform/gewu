package com.gewu.infrastructure.security;

import com.gewu.module.auth.mapper.SysPermissionMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.RestController;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 权限点启动自检（V2.22.0 R-B TB1）。
 *
 * <p>扫描全部 {@code @RestController} 的 {@code @PreAuthorize}（类级与方法级），
 * 抽取 {@code hasAuthority('key')} 中的 key，与 {@code sys_permission} 注册表逐一比对——
 * 注解里出现了未注册的 key 就在启动时抛错（fail-fast，防拼写漂移）。</p>
 *
 * <p>设计取舍：校验在运行期启动阶段而非编译期（注解值运行时可读）；DDL/种子数据不在本类校范围
 * （仅校注解→注册表单向）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PermissionRegistrySelfCheck {

    private final ApplicationContext applicationContext;
    private final SysPermissionMapper sysPermissionMapper;

    private static final Pattern HAS_AUTHORITY = Pattern.compile("hasAuthority\\('([^']+)'\\)");

    @EventListener(ApplicationReadyEvent.class)
    public void verify() {
        Set<String> registered = new HashSet<>(sysPermissionMapper.selectAllCodes());
        Set<String> annotated = new LinkedHashSet<>();
        Map<String, Object> controllers = applicationContext.getBeansWithAnnotation(RestController.class);
        for (Object bean : controllers.values()) {
            Class<?> target = ClassUtils.getUserClass(bean);
            collect(target.getAnnotation(PreAuthorize.class), annotated);
            for (Method m : target.getDeclaredMethods()) {
                PreAuthorize ann = AnnotatedElementUtils.findMergedAnnotation(m, PreAuthorize.class);
                collect(ann, annotated);
            }
        }
        Set<String> missing = new LinkedHashSet<>();
        for (String code : annotated) {
            if (!registered.contains(code)) {
                missing.add(code);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("[R-B] @PreAuthorize 权限点未在 sys_permission 注册（fail-fast）："
                    + missing + "；请补充 V24 迁移种子数据或修正注解拼写");
        }
        log.info("[R-B] 权限点启动自检通过：注解权限点 {} 个，注册表 {} 个", annotated.size(), registered.size());
    }

    private void collect(PreAuthorize ann, Set<String> out) {
        if (ann == null) {
            return;
        }
        Matcher m = HAS_AUTHORITY.matcher(ann.value());
        while (m.find()) {
            out.add(m.group(1));
        }
    }
}
