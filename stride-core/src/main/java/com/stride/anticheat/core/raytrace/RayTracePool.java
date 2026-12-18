package com.stride.anticheat.core.raytrace;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dedicated asynchronous thread pool for Anti-Xray, Anti-ESP, and Anti-Freecam raytracing.
 * Never blocks Netty or Folia/Paper region threads, and tracks execution time for telemetry.
 */
public final class RayTracePool implements AutoCloseable {
    private final ExecutorService executor;
    private final AtomicLong totalTasks = new AtomicLong();
    private final AtomicLong totalDurationNanos = new AtomicLong();
    private final AtomicLong maxDurationNanos = new AtomicLong();

    public RayTracePool(int threads) {
        int count = Math.max(2, threads);
        AtomicInteger idGen = new AtomicInteger(1);
        this.executor = Executors.newFixedThreadPool(count, r -> {
            Thread t = new Thread(r, "Stride-RayTrace-" + idGen.getAndIncrement());
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
    }

    public void submit(Runnable task) {
        if (executor.isShutdown()) {
            return;
        }
        executor.execute(() -> {
            long start = System.nanoTime();
            try {
                task.run();
            } finally {
                long elapsed = System.nanoTime() - start;
                totalTasks.incrementAndGet();
                totalDurationNanos.addAndGet(elapsed);
                maxDurationNanos.accumulateAndGet(elapsed, Math::max);
            }
        });
    }

    public double getAverageTaskMicros() {
        long count = totalTasks.get();
        return count == 0 ? 0.0 : (totalDurationNanos.get() / (double) count) / 1000.0;
    }

    public double getMaxTaskMicros() {
        return maxDurationNanos.get() / 1000.0;
    }

    public long getTotalTasks() {
        return totalTasks.get();
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
