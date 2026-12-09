package com.hollow.build.common.context;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 客户端真实 IP 解析工具。
 */
public final class ClientIpUtils {

    private ClientIpUtils() {
    }

    /**
     * 按反向代理约定依次从请求头或连接地址提取客户端真实 IP。
     */
    public static String resolve(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String ip = request.getHeader("X-Forwarded-For");
        if (isUnknown(ip)) {
            ip = request.getHeader("Proxy-Client-IP");
        }
        if (isUnknown(ip)) {
            ip = request.getHeader("WL-Proxy-Client-IP");
        }
        if (isUnknown(ip)) {
            ip = request.getRemoteAddr();
        }
        if (ip != null && ip.contains(",")) {
            ip = ip.split(",")[0].trim();
        }
        return ip;
    }

    private static boolean isUnknown(String ip) {
        return ip == null || ip.isEmpty() || "unknown".equalsIgnoreCase(ip);
    }
}
