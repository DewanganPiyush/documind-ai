package com.documind.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.documind.common.web.TraceIdFilter;
import com.documind.document.storage.FileStorageService;
import com.documind.document.storage.StorageException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.core.task.TaskRejectedException;

class FileDeletionListenerTest {

    private static final UUID DOC_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID USER_ID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String KEY = "33333333-3333-3333-3333-333333333333.pdf";

    private FileStorageService fileStorage;
    private SimpleMeterRegistry meters;
    private List<Duration> recordedSleeps;
    private FileDeletionListener listener;

    @BeforeEach
    void setUp() {
        fileStorage = mock(FileStorageService.class);
        meters = new SimpleMeterRegistry();
        recordedSleeps = new ArrayList<>();
        Executor directExecutor = Runnable::run;
        listener = new FileDeletionListener(
                fileStorage, directExecutor, meters, FileDeletionListener.DEFAULT_RETRY_DELAYS, recordedSleeps::add);
    }

    @Test
    void deletesImmediatelyAndPropagatesAndClearsTraceId() {
        AtomicReference<String> seenTraceId = new AtomicReference<>();
        when(fileStorage.deleteIfExists(KEY)).thenAnswer(inv -> {
            seenTraceId.set(MDC.get(TraceIdFilter.MDC_KEY));
            return true;
        });

        listener.onDocumentDeleted(new DocumentDeletedEvent(DOC_ID, USER_ID, KEY, "trace-del-1"));

        assertThat(seenTraceId.get()).isEqualTo("trace-del-1");
        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
        verify(fileStorage, times(1)).deleteIfExists(KEY);
        assertThat(recordedSleeps).isEmpty();
        assertThat(meters.counter("documind.storage.delete_retries").count()).isZero();
        assertThat(meters.counter("documind.storage.orphans.delete_failed").count()).isZero();
    }

    @Test
    void treatsAlreadyAbsentFileAsIdempotentSuccess() {
        when(fileStorage.deleteIfExists(KEY)).thenReturn(false);

        listener.onDocumentDeleted(new DocumentDeletedEvent(DOC_ID, USER_ID, KEY, "trace-del-2"));

        verify(fileStorage, times(1)).deleteIfExists(KEY);
        assertThat(recordedSleeps).isEmpty();
        assertThat(meters.counter("documind.storage.orphans.delete_failed").count()).isZero();
    }

    @Test
    void retriesThreeTimesWithConfiguredBackoffAndSucceedsOnFinalAttempt() {
        when(fileStorage.deleteIfExists(KEY))
                .thenThrow(new StorageException("locked 1", new RuntimeException("busy")))
                .thenThrow(new StorageException("locked 2", new RuntimeException("busy")))
                .thenThrow(new StorageException("locked 3", new RuntimeException("busy")))
                .thenReturn(true);

        listener.onDocumentDeleted(new DocumentDeletedEvent(DOC_ID, USER_ID, KEY, "trace-del-3"));

        verify(fileStorage, times(4)).deleteIfExists(KEY);
        assertThat(recordedSleeps).containsExactly(
                Duration.ofMillis(500),
                Duration.ofSeconds(2),
                Duration.ofSeconds(5));
        assertThat(meters.counter("documind.storage.delete_retries").count()).isEqualTo(3.0);
        assertThat(meters.counter("documind.storage.orphans.delete_failed").count()).isZero();
    }

    @Test
    void recordsFailureWithoutThrowingWhenAllAttemptsFail() {
        when(fileStorage.deleteIfExists(KEY))
                .thenThrow(new StorageException("permission denied", new RuntimeException("denied")));

        listener.onDocumentDeleted(new DocumentDeletedEvent(DOC_ID, USER_ID, KEY, "trace-del-4"));

        verify(fileStorage, times(4)).deleteIfExists(KEY);
        assertThat(recordedSleeps).hasSize(3);
        assertThat(meters.counter("documind.storage.delete_retries").count()).isEqualTo(3.0);
        assertThat(meters.counter("documind.storage.orphans.delete_failed").count()).isEqualTo(1.0);
    }

    @Test
    void handlesRejectedTaskGracefullyForReconciliation() {
        Executor rejecting = mock(Executor.class);
        doThrow(new TaskRejectedException("queue full")).when(rejecting).execute(any());
        FileDeletionListener rejectingListener = new FileDeletionListener(
                fileStorage, rejecting, meters, FileDeletionListener.DEFAULT_RETRY_DELAYS, recordedSleeps::add);

        rejectingListener.onDocumentDeleted(new DocumentDeletedEvent(DOC_ID, USER_ID, KEY, "trace-del-5"));

        assertThat(meters.counter("documind.storage.orphans.delete_failed").count()).isEqualTo(1.0);
        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void stopsRetryingAndRestoresInterruptFlagWhenSleepIsInterrupted() {
        when(fileStorage.deleteIfExists(KEY))
                .thenThrow(new StorageException("locked", new RuntimeException("busy")));
        FileDeletionListener interruptingListener = new FileDeletionListener(
                fileStorage, Runnable::run, meters, FileDeletionListener.DEFAULT_RETRY_DELAYS,
                delay -> {
                    throw new InterruptedException("shutdown");
                });

        try {
            interruptingListener.onDocumentDeleted(new DocumentDeletedEvent(DOC_ID, USER_ID, KEY, "trace-int"));

            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(fileStorage, times(1)).deleteIfExists(KEY);
            assertThat(meters.counter("documind.storage.delete_retries").count()).isEqualTo(1.0);
            assertThat(meters.counter("documind.storage.orphans.delete_failed").count()).isEqualTo(1.0);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void preservesCallerMdcAndGeneratesTraceIdWhenBlank() {
        AtomicReference<String> seenTrace = new AtomicReference<>();
        when(fileStorage.deleteIfExists(KEY)).thenAnswer(inv -> {
            seenTrace.set(MDC.get(TraceIdFilter.MDC_KEY));
            return true;
        });

        MDC.put(TraceIdFilter.MDC_KEY, "caller-trace");
        try {
            listener.onDocumentDeleted(new DocumentDeletedEvent(DOC_ID, USER_ID, KEY, "   "));
            assertThat(seenTrace.get()).isEqualTo("caller-trace");
            assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isEqualTo("caller-trace");
        } finally {
            MDC.clear();
        }

        listener.onDocumentDeleted(new DocumentDeletedEvent(DOC_ID, USER_ID, KEY, null));
        assertThat(seenTrace.get()).matches("[0-9a-f]{16}");
        assertThat(MDC.get(TraceIdFilter.MDC_KEY)).isNull();
    }
}
