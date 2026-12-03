package com.hollow.build.imagehost;

import com.alibaba.fastjson2.JSON;
import com.hollow.build.common.ApiResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class ImageHostRequestFilter extends OncePerRequestFilter {

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + ImageHostController.API_PATH + "/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String contentType = request.getContentType();
        boolean upload = "POST".equals(request.getMethod());
        // 在 Servlet 的 multipart 处理之前拦截，避免公开入口使用全局上传大小配置。
        if ((upload && !MediaType.APPLICATION_OCTET_STREAM_VALUE.equalsIgnoreCase(contentType))
                || (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/"))) {
            reject(response, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "请直接上传图片数据");
        } else if (upload && request.getContentLengthLong() > ImageHostController.MAX_BYTES) {
            reject(response, HttpStatus.PAYLOAD_TOO_LARGE, "图片不能超过 10 MB");
        } else {
            chain.doFilter(request, response);
        }
    }

    private static void reject(HttpServletResponse response, HttpStatus status, String message) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(JSON.toJSONString(new ApiResponse<>(status.value(), message)));
    }
}
