package com.documind.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.documind.common.config.MdcTaskDecorator;
import com.documind.common.web.TraceIdFilter;
import com.documind.document.DocumentReprocessedEvent;
import com.documind.document.DocumentStatus;
import com.documind.document.DocumentUploadedEvent;
import com.documind.ingestion.DocumentAttemptRepository.RecoveredDocument;
import com.documind.ingestion.ProcessingRecoveryJob.RecoveryReport;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class DocumentProcessingDispatcherTest {

    @Test
    void propagatesTraceIdIntoWorkerThreadAndClearsMdcAfterExecution() throws Exception {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(2);
        executor.setThreadNamePrefix("doc-proc-test-");
        executor.setTaskDecorator(new MdcTaskDecorator());
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();

        try {
            DocumentProcessingService service = mock(DocumentProcessingService.class);
            SimpleMeterRegistry meters = new SimpleMeterRegistry();
            DocumentProcessingDispatcher dispatcher = new DocumentProcessingDispatcher(executor, service, meters);
            UUID docId = UUID.randomUUID();
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<String> workerTraceId = new AtomicReference<>();

            doAnswer(inv -> {
                workerTraceId.set(MDC.get(TraceIdFilter.MDC_KEY));
                done.countDown();
                return null;
            }).when(service).processDocument(docId);

            assertThat(dispatcher.submit(docId, "trace-xyz-789")).isTrue();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(workerTraceId.get()).isEqualTo("trace-xyz-789");
            assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
        } finally {
            executor.shutdown();
        }
    }

    @Test
    void handlesTaskRejectedExceptionSafelyAndCountsRejection() {
        ThreadPoolTaskExecutor executor = mock(ThreadPoolTaskExecutor.class);
        DocumentProcessingService service = mock(DocumentProcessingService.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        DocumentProcessingDispatcher dispatcher = new DocumentProcessingDispatcher(executor, service, meters);

        doThrow(new TaskRejectedException("queue full")).when(executor).execute(any(Runnable.class));

        boolean accepted = dispatcher.submit(UUID.randomUUID(), "trace-full");

        assertThat(accepted).isFalse();
        assertThat(meters.counter("documind.processing.rejected").count()).isEqualTo(1.0);
        verify(service, never()).processDocument(any());
    }

    @Test
    void recoveryJobStopsSubmittingWhenQueueIsSaturatedWithoutLosingDocuments() {
        DocumentAttemptRepository attemptRepo = mock(DocumentAttemptRepository.class);
        DocumentProcessingDispatcher dispatcher = mock(DocumentProcessingDispatcher.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        ProcessingProperties props = new ProcessingProperties(
                Duration.ofMinutes(5), Duration.ofSeconds(15), 3,
                Duration.ofMinutes(30), Duration.ofSeconds(60), Duration.ofMinutes(2));
        ProcessingRecoveryJob job = new ProcessingRecoveryJob(attemptRepo, dispatcher, props, meters);

        UUID doc1 = UUID.randomUUID();
        UUID doc2 = UUID.randomUUID();
        UUID exhausted = UUID.randomUUID();
        when(attemptRepo.recoverExpiredLeases(eq(3), anyString())).thenReturn(List.of(
                new RecoveredDocument(doc1, DocumentStatus.UPLOADED, 1),
                new RecoveredDocument(doc2, DocumentStatus.UPLOADED, 2),
                new RecoveredDocument(exhausted, DocumentStatus.FAILED, 3)));
        when(dispatcher.submit(any(), anyString())).thenReturn(false);

        RecoveryReport report = job.recover();

        assertThat(report.requeuedCount()).isEqualTo(2);
        assertThat(report.exhaustedCount()).isEqualTo(1);
        assertThat(report.rejectedCount()).isEqualTo(2);
        assertThat(report.staleSubmittedCount()).isZero();
        verify(dispatcher).submit(eq(doc1), anyString());
        verify(dispatcher, never()).submit(eq(doc2), anyString());
        verify(attemptRepo, never()).findStaleUploaded(any(), anyInt());
        assertThat(meters.counter("documind.processing.requeued").count()).isEqualTo(2.0);
        assertThat(meters.counter("documind.processing.recovered_failed").count()).isEqualTo(1.0);
    }

    @Test
    void eventListenersSubmitWithEventTraceIdAndRestoreCallerMdc() {
        ThreadPoolTaskExecutor executor = mock(ThreadPoolTaskExecutor.class);
        DocumentProcessingService service = mock(DocumentProcessingService.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        DocumentProcessingDispatcher dispatcher = new DocumentProcessingDispatcher(executor, service, meters);
        AtomicReference<String> seenInWorker = new AtomicReference<>();

        doAnswer(inv -> {
            inv.<Runnable>getArgument(0).run();
            return null;
        }).when(executor).execute(any(Runnable.class));

        UUID uploadedId = UUID.randomUUID();
        UUID reprocessedId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        doAnswer(inv -> {
            seenInWorker.set(MDC.get(TraceIdFilter.MDC_KEY));
            return null;
        }).when(service).processDocument(uploadedId);

        MDC.put(TraceIdFilter.MDC_KEY, "caller-trace");
        try {
            dispatcher.onDocumentUploaded(new DocumentUploadedEvent(uploadedId, userId, "upload-trace"));
            assertThat(seenInWorker.get()).isEqualTo("upload-trace");
            assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isEqualTo("caller-trace");

            doAnswer(inv -> {
                seenInWorker.set(MDC.get(TraceIdFilter.MDC_KEY));
                return null;
            }).when(service).processDocument(reprocessedId);

            dispatcher.onDocumentReprocessed(new DocumentReprocessedEvent(reprocessedId, userId, "reprocess-trace"));
            assertThat(seenInWorker.get()).isEqualTo("reprocess-trace");
            assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isEqualTo("caller-trace");
        } finally {
            MDC.clear();
        }
    }

    @Test
    void catchesLeaseLostAndUnexpectedFailuresAndResolvesMissingTraceId() {
        ThreadPoolTaskExecutor executor = mock(ThreadPoolTaskExecutor.class);
        DocumentProcessingService service = mock(DocumentProcessingService.class);
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        DocumentProcessingDispatcher dispatcher = new DocumentProcessingDispatcher(executor, service, meters);
        UUID leaseDocId = UUID.randomUUID();
        UUID boomDocId = UUID.randomUUID();
        UUID generatedDocId = UUID.randomUUID();
        AtomicReference<String> generatedTrace = new AtomicReference<>();

        doAnswer(inv -> {
            inv.<Runnable>getArgument(0).run();
            return null;
        }).when(executor).execute(any(Runnable.class));

        doThrow(new LeaseLostException(leaseDocId, UUID.randomUUID())).when(service).processDocument(leaseDocId);
        doThrow(new IllegalStateException("unexpected boom")).when(service).processDocument(boomDocId);
        doAnswer(inv -> {
            generatedTrace.set(MDC.get(TraceIdFilter.MDC_KEY));
            return null;
        }).when(service).processDocument(generatedDocId);

        assertThat(dispatcher.submit(leaseDocId, "lease-trace")).isTrue();
        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();

        assertThat(dispatcher.submit(boomDocId, "boom-trace")).isTrue();
        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();

        MDC.put(TraceIdFilter.MDC_KEY, "from-mdc");
        try {
            assertThat(dispatcher.submit(generatedDocId, "   ")).isTrue();
            assertThat(generatedTrace.get()).isEqualTo("from-mdc");
            assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isEqualTo("from-mdc");
        } finally {
            MDC.clear();
        }

        assertThat(dispatcher.submit(generatedDocId, null)).isTrue();
        assertThat(generatedTrace.get()).matches("[0-9a-f]{16}");
        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
    }
}
