package com.hollow.build.common.context;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * 最外层请求上下文与全链路 {@code traceId} 过滤器。
 * <p>
 * 优先级高于图床过滤器和 Spring Security 过滤链，确保鉴权失败（401）、限流拦截（429）
 * 以及 MVC 异步派发（{@code CompletableFuture} / {@code SseEmitter}）阶段均能携带统一的 {@code traceId} 与客户端 IP。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestContextFilter extends OncePerRequestFilter {

    static final String REQUEST_CONTEXT_ATTR = RequestContextFilter.class.getName() + ".CONTEXT";

    /** 校验外部传入的 X-Request-Id，防止超长内容或换行符日志注入 */
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        RequestContext context = resolveOrCreateContext(request);
        response.setHeader(RequestContextHolder.REQUEST_ID_HEADER, context.requestId());

        try (var ignored = RequestContextHolder.open(context)) {
            filterChain.doFilter(request, response);
        }
    }

    private static RequestContext resolveOrCreateContext(HttpServletRequest request) {
        Object existing = request.getAttribute(REQUEST_CONTEXT_ATTR);
        if (existing instanceof RequestContext requestContext) {
            return requestContext;
        }
        String incomingId = request.getHeader(RequestContextHolder.REQUEST_ID_HEADER);
        String requestId = isValidRequestId(incomingId)
                ? incomingId.trim()
                : RequestContext.newRequestId();
        String clientIp = ClientIpUtils.resolve(request);
        RequestContext created = RequestContext.forHttp(requestId, clientIp);
        request.setAttribute(REQUEST_CONTEXT_ATTR, created);
        return created;
    }

    private static boolean isValidRequestId(String candidate) {
        return candidate != null && SAFE_REQUEST_ID.matcher(candidate.trim()).matches();
    }
}
