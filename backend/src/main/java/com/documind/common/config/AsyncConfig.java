package com.documind.common.config;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Configures the bounded executor used for asynchronous document processing.
 *
 * <p>Uses {@link ThreadPoolExecutor.AbortPolicy} so queue saturation raises {@code TaskRejectedException};
 * rejected documents stay {@code UPLOADED} in PostgreSQL and are picked up by {@code ProcessingRecoveryJob}.
 */
@Configuration(proxyBeanMethods = false)
@EnableAsync
public class AsyncConfig {

    public static final String DOCUMENT_PROCESSING_EXECUTOR = "documentProcessingExecutor";
    public static final String FILE_DELETION_EXECUTOR = "fileDeletionExecutor";

    @Bean(name = DOCUMENT_PROCESSING_EXECUTOR)
    public ThreadPoolTaskExecutor documentProcessingExecutor(ProcessingExecutorProperties props) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(props.corePoolSize());
        executor.setMaxPoolSize(props.maxPoolSize());
        executor.setQueueCapacity(props.queueCapacity());
        executor.setThreadNamePrefix("doc-proc-");
        executor.setTaskDecorator(new MdcTaskDecorator());
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(props.awaitTerminationSeconds());
        executor.initialize();
        return executor;
    }

    @Bean(name = FILE_DELETION_EXECUTOR)
    public ThreadPoolTaskExecutor fileDeletionExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("file-del-");
        executor.setTaskDecorator(new MdcTaskDecorator());
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(15);
        executor.initialize();
        return executor;
    }
}
