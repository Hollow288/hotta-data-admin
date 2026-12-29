package com.hollow.build.config;

import com.hollow.build.common.context.ContextPropagatingTaskDecorator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.concurrent.Executors;

/**
 * 异步任务配置类，启用虚拟线程池并配置上下文（RequestContext / MDC）跨线程透传
 */
@Configuration
@EnableAsync
public class AsyncConfig implements WebMvcConfigurer {

    /**
     * 创建基于虚拟线程且自动透传 {@code RequestContext} 与 {@code MDC} 的任务执行器
     *
     * @return 虚拟线程任务执行器
     */
    @Bean("taskExecutor")
    public AsyncTaskExecutor taskExecutor() {
        TaskExecutorAdapter adapter = new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
        adapter.setTaskDecorator(new ContextPropagatingTaskDecorator());
        return adapter;
    }

    /**
     * 配置 Spring MVC 异步请求支持，设置执行器和超时时间
     *
     * @param configurer 异步支持配置器
     */
    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setTaskExecutor(taskExecutor());
        configurer.setDefaultTimeout(300_000); // 对齐 AI 对话 300s 读超时，避免高强度思考被 MVC 提前掐断
    }
}
