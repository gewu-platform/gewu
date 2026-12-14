package com.gewu.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 异步执行器配置
 *
 * knowledgeExecutor：知识库索引（既有 @Async 引用，此前无 bean 定义走 fallback）；
 * monitorExecutor：LLM 调用日志异步落库（P6）；
 * memoryExecutor：V2.11.0 R4 长期记忆 embedding 异步重算（轻量池，401 时标 failed 不阻断）。
 */
@Configuration
@EnableAsync
public class AsyncConfig {

    @Bean("knowledgeExecutor")
    public Executor knowledgeExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("kb-index-");
        // P1/mid-02：拒绝策略从 CallerRuns 改为 Abort——CallerRuns 会在 HTTP 请求线程上
        // 同步解析/嵌入大文档（分钟级），拖死请求；队列满时任务方 catch RejectedExecutionException
        // 把文档标记 failed 并给可读提示（KnowledgeIndexingService.tryProcessDocumentAsync）。
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        return executor;
    }

    @Bean("memoryExecutor")
    public Executor memoryExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(100);
        executor.setThreadNamePrefix("memory-emb-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }

    @Bean("monitorExecutor")
    public Executor monitorExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(500);
        executor.setThreadNamePrefix("llm-log-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }
}
