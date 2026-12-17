package com.smartdoorbell.gateway.service.photo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared bounded daemon worker pool for parallelizing independent strips and
 * rows inside {@link PhotoDenoiser}.
 *
 * <p>Worker threads run at {@code Thread.NORM_PRIORITY - 1} so HTTP
 * {@code /trigger} and SSE threads are not starved on the Raspberry Pi.
 * Any stage invoked from inside a pool worker thread runs inline so nested
 * calls (for example {@link PlaneOps#median3x3} inside
 * {@link GrainFilter#smoothColour}) can never deadlock even on 1-2 core hosts.
 */
final class PhotoWorkerPool {

    static final int WORKERS = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
    private static final int MIN_PARALLEL_PIXELS = 4096;
    private static final ThreadLocal<Boolean> WORKER_THREAD = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ExecutorService POOL = createPool();

    @FunctionalInterface
    interface RangeTask {
        void run(int start, int end);
    }

    @FunctionalInterface
    interface StripTask {
        void run(int start, int count);
    }

    private PhotoWorkerPool() {}

    private static ExecutorService createPool() {
        if (WORKERS <= 1) {
            return null;
        }
        AtomicInteger nextId = new AtomicInteger(1);
        return Executors.newFixedThreadPool(WORKERS, runnable -> {
            Thread thread = new Thread(() -> {
                WORKER_THREAD.set(Boolean.TRUE);
                try {
                    runnable.run();
                } finally {
                    WORKER_THREAD.remove();
                }
            }, "photo-denoiser-" + nextId.getAndIncrement());
            thread.setDaemon(true);
            thread.setPriority(Thread.NORM_PRIORITY - 1);
            return thread;
        });
    }

    static boolean isWorkerThread() {
        return Boolean.TRUE.equals(WORKER_THREAD.get());
    }

    static boolean shouldRunInline() {
        return WORKERS <= 1 || isWorkerThread();
    }

    static void parallelRows(int width, int height, RangeTask task) {
        if (width <= 0 || height <= 0) {
            return;
        }
        long totalPixels = (long) width * height;
        if (shouldRunInline() || height < 2 || totalPixels < MIN_PARALLEL_PIXELS) {
            task.run(0, height);
            return;
        }
        int taskCount = Math.min(WORKERS, height);
        List<Future<?>> futures = new ArrayList<>(taskCount);
        int base = height / taskCount;
        int remainder = height % taskCount;
        int start = 0;
        try {
            for (int i = 0; i < taskCount; i++) {
                int len = base + (i < remainder ? 1 : 0);
                int from = start;
                int to = start + len;
                start = to;
                futures.add(POOL.submit(() -> task.run(from, to)));
            }
            awaitAll(futures);
        } catch (Throwable t) {
            cancelAll(futures);
            throw t;
        }
    }

    static void parallelStrips(int total, int stripSize, StripTask task) {
        if (total <= 0) {
            return;
        }
        int stripCount = (total + stripSize - 1) / stripSize;
        if (shouldRunInline() || stripCount <= 1) {
            for (int start = 0; start < total; start += stripSize) {
                task.run(start, Math.min(stripSize, total - start));
            }
            return;
        }
        List<Future<?>> futures = new ArrayList<>(stripCount);
        try {
            for (int start = 0; start < total; start += stripSize) {
                int pos = start;
                int len = Math.min(stripSize, total - start);
                futures.add(POOL.submit(() -> task.run(pos, len)));
            }
            awaitAll(futures);
        } catch (Throwable t) {
            cancelAll(futures);
            throw t;
        }
    }

    static <T> Future<T> submit(Callable<T> task) {
        if (POOL == null) {
            throw new IllegalStateException("PhotoWorkerPool has no background executor when WORKERS <= 1");
        }
        return POOL.submit(task);
    }

    static <T> T await(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for photo worker", e);
        } catch (ExecutionException e) {
            throw unwrap(e.getCause());
        }
    }

    private static void awaitAll(List<Future<?>> futures) {
        for (Future<?> future : futures) {
            await(future);
        }
    }

    private static void cancelAll(List<Future<?>> futures) {
        for (Future<?> future : futures) {
            future.cancel(true);
        }
    }

    private static RuntimeException unwrap(Throwable cause) {
        if (cause instanceof RuntimeException runtime) {
            return runtime;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        return new IllegalStateException("Photo worker failed", cause);
    }
}
