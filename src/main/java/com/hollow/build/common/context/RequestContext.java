package com.hollow.build.common.context;

import java.util.UUID;

/**
 * 单次请求或后台任务的横切上下文（不可变对象）。
 *
 * @param requestId       全链路追踪 ID（同时同步至 SLF4J MDC 的 {@code traceId}）
 * @param clientIp        客户端真实 IP；后台任务中为来源标识（如 {@code scheduler} / {@code mq}）
 * @param source          执行入口来源（{@code http} / {@code mq} / {@code scheduler}）
 * @param startTimeMillis 请求或任务开始时间戳（毫秒）
 */
public record RequestContext(
        String requestId,
        String clientIp,
        String source,
        long startTimeMillis
) {

    public static final String SOURCE_HTTP = "http";
    public static final String SOURCE_MQ = "mq";
    public static final String SOURCE_SCHEDULER = "scheduler";

    public static String newRequestId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static RequestContext forHttp(String requestId, String clientIp) {
        String id = (requestId == null || requestId.isBlank()) ? newRequestId() : requestId.trim();
        return new RequestContext(id, clientIp, SOURCE_HTTP, System.currentTimeMillis());
    }

    public static RequestContext forMq(String taskId) {
        String id = (taskId == null || taskId.isBlank()) ? newRequestId() : taskId.trim();
        return new RequestContext(id, SOURCE_MQ, SOURCE_MQ, System.currentTimeMillis());
    }

    public static RequestContext forScheduler(String jobName) {
        String prefix = (jobName == null || jobName.isBlank()) ? "job" : jobName.trim();
        String id = prefix + "-" + newRequestId().substring(0, 12);
        return new RequestContext(id, SOURCE_SCHEDULER, SOURCE_SCHEDULER, System.currentTimeMillis());
    }

    public RequestContext withRequestId(String newRequestId) {
        String id = (newRequestId == null || newRequestId.isBlank()) ? this.requestId : newRequestId.trim();
        return new RequestContext(id, this.clientIp, this.source, this.startTimeMillis);
    }
}
