package com.gewu.infrastructure.tenant;

import java.util.concurrent.Callable;

/**
 * 租户上下文（V3.0.0 R2 T2.4）：请求级 ThreadLocal。
 *
 * <p>由 {@link TenantContextFilter} 在请求入口从库内查询设置（T2.3 隔离判定以库内为准，
 * 不信任 JWT claim）；MyBatis 拦截器读此处做自动 tenant_id 过滤。</p>
 *
 * <p>默认 0 = 未设置（不过滤，兼容尚未接入租户上下文的链路与后台任务；
 * 显式开启租户过滤的表通过拦截器 onlyTables 名单控制）。</p>
 */
public final class TenantContext {

    /** 0 = 未设置（旁路过滤——后台/内部任务与未接入链路） */
    public static final long NO_TENANT = 0L;

    private static final ThreadLocal<Long> TENANT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static void set(Long tenantId) {
        TENANT.set(tenantId);
    }

    public static Long get() {
        return TENANT.get();
    }

    public static long getOrDefault() {
        Long v = TENANT.get();
        return v != null ? v : NO_TENANT;
    }

    public static boolean isSet() {
        Long v = TENANT.get();
        return v != null;
    }

    public static void clear() {
        TENANT.remove();
    }

    /** 包裹执行（异步线程传递租户上下文用） */
    public static <T> T callWith(Long tenantId, Callable<T> action) throws Exception {
        Long prev = TENANT.get();
        TENANT.set(tenantId);
        try {
            return action.call();
        } finally {
            if (prev == null) {
                TENANT.remove();
            } else {
                TENANT.set(prev);
            }
        }
    }
}
