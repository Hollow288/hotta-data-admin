package com.hollow.build.common.context;

import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

import java.util.Map;

/**
 * 异步任务上下文装饰器：将提交任务线程的 {@link RequestContext} 与 SLF4J {@link MDC}
 * 自动拷贝至异步执行线程（含 Java 21 虚拟线程），并在执行完毕后可靠清理。
 */
public class ContextPropagatingTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        RequestContext capturedContext = RequestContextHolder.get();
        Map<String, String> capturedMdc = MDC.getCopyOfContextMap();

        return () -> {
            RequestContext previousContext = RequestContextHolder.get();
            Map<String, String> previousMdc = MDC.getCopyOfContextMap();
            try {
                if (capturedMdc != null) {
                    MDC.setContextMap(capturedMdc);
                } else {
                    MDC.clear();
                }
                if (capturedContext != null) {
                    RequestContextHolder.set(capturedContext);
                }
                runnable.run();
            } finally {
                RequestContextHolder.clear();
                if (previousMdc != null) {
                    MDC.setContextMap(previousMdc);
                } else {
                    MDC.clear();
                }
                if (previousContext != null) {
                    RequestContextHolder.set(previousContext);
                }
            }
        };
    }
}
