package com.hollow.build.common.context;

import org.slf4j.MDC;

/**
 * 基于 {@link ThreadLocal} 的请求上下文持有器，并与 SLF4J {@link MDC} 的 {@code traceId} 保持联动。
 * <p>
 * 任何写入操作都必须在 {@code finally} 中调用 {@link #clear()}，
 * 或优先使用 {@code try (var ignored = RequestContextHolder.open(ctx))} 自动清理与恢复。
 */
public final class RequestContextHolder {

    public static final String MDC_TRACE_ID_KEY = "traceId";
    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    private static final ThreadLocal<RequestContext> CONTEXT = new ThreadLocal<>();

    private RequestContextHolder() {
    }

    /**
     * 绑定上下文到当前线程，并同步更新 MDC 中的 {@code traceId}。
     */
    public static void set(RequestContext context) {
        if (context == null) {
            clear();
            return;
        }
        CONTEXT.set(context);
        if (context.requestId() != null && !context.requestId().isBlank()) {
            MDC.put(MDC_TRACE_ID_KEY, context.requestId());
        } else {
            MDC.remove(MDC_TRACE_ID_KEY);
        }
    }

    /**
     * 获取当前线程绑定的上下文；未绑定时返回 {@code null}。
     */
    public static RequestContext get() {
        return CONTEXT.get();
    }

    /**
     * 获取当前链路追踪 ID；若 {@link RequestContext} 未设置则回退读取 MDC，均无则返回 {@code null}。
     */
    public static String getRequestId() {
        RequestContext context = CONTEXT.get();
        if (context != null && context.requestId() != null && !context.requestId().isBlank()) {
            return context.requestId();
        }
        return MDC.get(MDC_TRACE_ID_KEY);
    }

    /**
     * 获取当前链路追踪 ID；若当前无上下文（如脱离过滤器的直接调用），则生成一个新 ID。
     */
    public static String getOrCreateRequestId() {
        String requestId = getRequestId();
        return (requestId == null || requestId.isBlank()) ? RequestContext.newRequestId() : requestId;
    }

    /**
     * 获取当前请求的客户端 IP（或后台任务来源标识）；未绑定时返回 {@code null}。
     */
    public static String getClientIp() {
        RequestContext context = CONTEXT.get();
        return context != null ? context.clientIp() : null;
    }

    /**
     * 清理当前线程的 {@link ThreadLocal} 与 MDC {@code traceId}，防止线程复用造成串号或内存泄漏。
     */
    public static void clear() {
        CONTEXT.remove();
        MDC.remove(MDC_TRACE_ID_KEY);
    }

    /**
     * 开启一个自动恢复/清理的作用域，配合 try-with-resources 使用。
     */
    public static Scope open(RequestContext context) {
        RequestContext previousContext = CONTEXT.get();
        String previousTraceId = MDC.get(MDC_TRACE_ID_KEY);
        set(context);
        return () -> {
            if (previousContext != null) {
                set(previousContext);
            } else {
                CONTEXT.remove();
                if (previousTraceId != null) {
                    MDC.put(MDC_TRACE_ID_KEY, previousTraceId);
                } else {
                    MDC.remove(MDC_TRACE_ID_KEY);
                }
            }
        };
    }

    /**
     * 在保留当前 {@code clientIp}、{@code source} 等信息的前提下，临时切换子作用域的 {@code requestId}
     *（例如模拟交易中将单轮 {@code runId} 作为 Agent 调用链的 {@code requestId}）。
     */
    public static Scope withRequestId(String requestId) {
        RequestContext current = CONTEXT.get();
        RequestContext next = current != null
                ? current.withRequestId(requestId)
                : RequestContext.forHttp(requestId, null);
        return open(next);
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
