package com.hollow.build.common.context;

import com.hollow.build.config.AsyncConfig;
import jakarta.servlet.FilterChain;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.apache.logging.log4j.message.SimpleMessage;
import org.apache.logging.log4j.util.SortedArrayStringMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RequestContextPropagationTest {

    @AfterEach
    void tearDown() {
        RequestContextHolder.clear();
        MDC.clear();
    }

    @Test
    void holderSynchronizesMdcAndRestoresNestedScopes() {
        RequestContext outer = RequestContext.forHttp("req-outer", "203.0.113.10");
        try (var outerScope = RequestContextHolder.open(outer)) {
            assertThat(RequestContextHolder.getRequestId()).isEqualTo("req-outer");
            assertThat(RequestContextHolder.getClientIp()).isEqualTo("203.0.113.10");
            assertThat(MDC.get(RequestContextHolder.MDC_TRACE_ID_KEY)).isEqualTo("req-outer");

            try (var innerScope = RequestContextHolder.withRequestId("run-inner-001")) {
                assertThat(RequestContextHolder.getRequestId()).isEqualTo("run-inner-001");
                assertThat(RequestContextHolder.getClientIp()).isEqualTo("203.0.113.10");
                assertThat(MDC.get(RequestContextHolder.MDC_TRACE_ID_KEY)).isEqualTo("run-inner-001");
            }

            assertThat(RequestContextHolder.getRequestId()).isEqualTo("req-outer");
            assertThat(MDC.get(RequestContextHolder.MDC_TRACE_ID_KEY)).isEqualTo("req-outer");
        }

        assertThat(RequestContextHolder.get()).isNull();
        assertThat(MDC.get(RequestContextHolder.MDC_TRACE_ID_KEY)).isNull();
    }

    @Test
    void filterPopulatesContextAndEchoesSafeHeaderAndCleansUpAfterChain() throws Exception {
        TraceContextFilter filter = new TraceContextFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/agent/ask");
        request.addHeader("X-Request-Id", "trace-abc_123");
        request.addHeader("X-Forwarded-For", "198.51.100.8, 10.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<RequestContext> observedContext = new AtomicReference<>();
        AtomicReference<String> observedMdc = new AtomicReference<>();

        FilterChain chain = (req, res) -> {
            observedContext.set(RequestContextHolder.get());
            observedMdc.set(MDC.get(RequestContextHolder.MDC_TRACE_ID_KEY));
        };

        filter.doFilter(request, response, chain);

        assertThat(response.getHeader("X-Request-Id")).isEqualTo("trace-abc_123");
        assertThat(observedContext.get()).isNotNull();
        assertThat(observedContext.get().requestId()).isEqualTo("trace-abc_123");
        assertThat(observedContext.get().clientIp()).isEqualTo("198.51.100.8");
        assertThat(observedMdc.get()).isEqualTo("trace-abc_123");
        assertThat(RequestContextHolder.get()).isNull();
        assertThat(MDC.get(RequestContextHolder.MDC_TRACE_ID_KEY)).isNull();
    }

    @Test
    void filterRejectsUnsafeIncomingRequestIdAndGeneratesCleanId() throws Exception {
        TraceContextFilter filter = new TraceContextFilter();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/fund/list");
        request.addHeader("X-Request-Id", "malicious\r\nFAKE-LOG");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<String> observedMdc = new AtomicReference<>();
        filter.doFilter(request, response, (req, res) ->
                observedMdc.set(MDC.get(RequestContextHolder.MDC_TRACE_ID_KEY)));

        String generated = response.getHeader("X-Request-Id");
        assertThat(generated).isNotBlank().hasSize(32).doesNotContain("\r", "\n");
        assertThat(observedMdc.get()).isEqualTo(generated);
        assertThat(RequestContextHolder.get()).isNull();
    }

    @Test
    void virtualThreadTaskExecutorPropagatesRequestContextAndMdc() throws Exception {
        AsyncTaskExecutor executor = new AsyncConfig().taskExecutor();
        AtomicBoolean isVirtual = new AtomicBoolean();
        AtomicReference<String> asyncRequestId = new AtomicReference<>();
        AtomicReference<String> asyncClientIp = new AtomicReference<>();
        AtomicReference<String> asyncMdcTraceId = new AtomicReference<>();
        AtomicReference<String> asyncCustomMdc = new AtomicReference<>();

        try (var scope = RequestContextHolder.open(RequestContext.forHttp("vt-trace-99", "203.0.113.99"))) {
            MDC.put("customKey", "customVal");
            CompletableFuture.runAsync(() -> {
                isVirtual.set(Thread.currentThread().isVirtual());
                asyncRequestId.set(RequestContextHolder.getRequestId());
                asyncClientIp.set(RequestContextHolder.getClientIp());
                asyncMdcTraceId.set(MDC.get(RequestContextHolder.MDC_TRACE_ID_KEY));
                asyncCustomMdc.set(MDC.get("customKey"));
            }, executor).get(5, TimeUnit.SECONDS);
        }

        assertThat(isVirtual.get()).isTrue();
        assertThat(asyncRequestId.get()).isEqualTo("vt-trace-99");
        assertThat(asyncClientIp.get()).isEqualTo("203.0.113.99");
        assertThat(asyncMdcTraceId.get()).isEqualTo("vt-trace-99");
        assertThat(asyncCustomMdc.get()).isEqualTo("customVal");
    }

    @Test
    void log4j2PatternPrintsTraceIdOnlyWhenPresent() {
        PatternLayout layout = PatternLayout.newBuilder()
                .withPattern("%d{yyyy-MM-dd HH:mm:ss.SSS} %5p --- [%15.15t] %notEmpty{[%X{traceId}] }%-40.40c{1.} : %m%n")
                .build();

        SortedArrayStringMap withTrace = new SortedArrayStringMap();
        withTrace.putValue("traceId", "req-log-888");
        String formattedWithTrace = layout.toSerializable(Log4jLogEvent.newBuilder()
                .setLoggerName("com.hollow.build.agent.router.AgentRouter")
                .setLevel(Level.INFO)
                .setContextData(withTrace)
                .setMessage(new SimpleMessage("路由判定完成"))
                .build());
        assertThat(formattedWithTrace).contains("[req-log-888] c.h.b.a.r.AgentRouter");

        String formattedWithoutTrace = layout.toSerializable(Log4jLogEvent.newBuilder()
                .setLoggerName("com.hollow.build.HottaDataAdminApplication")
                .setLevel(Level.INFO)
                .setContextData(new SortedArrayStringMap())
                .setMessage(new SimpleMessage("应用启动完成"))
                .build());
        assertThat(formattedWithoutTrace).doesNotContain("[]").contains("c.h.b.HottaDataAdminApplication");
    }

    @Test
    void traceContextFilterAndAsyncConfigCoexistWithSpringBootWebMvcAutoConfiguration() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        WebMvcAutoConfiguration.class,
                        TaskExecutionAutoConfiguration.class
                ))
                .withUserConfiguration(TraceContextFilter.class, AsyncConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasBean("traceContextFilter");
                    assertThat(context).hasBean("requestContextFilter");
                    assertThat(context).hasBean("taskExecutor");
                    assertThat(context.getBean("traceContextFilter")).isInstanceOf(TraceContextFilter.class);
                    assertThat(context.getBean("requestContextFilter"))
                            .isInstanceOf(org.springframework.web.filter.RequestContextFilter.class);
                });
    }

    @Test
    void asyncConfigSets300SecondMvcAsyncTimeout() {
        AsyncSupportConfigurer configurer = mock(AsyncSupportConfigurer.class);
        new AsyncConfig().configureAsyncSupport(configurer);

        verify(configurer).setTaskExecutor(any(AsyncTaskExecutor.class));
        verify(configurer).setDefaultTimeout(300_000L);
    }
}
