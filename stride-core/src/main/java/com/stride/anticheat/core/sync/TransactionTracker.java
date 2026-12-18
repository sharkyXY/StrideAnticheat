package com.stride.anticheat.core.sync;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

/**
 * Ping/Pong transaction synchronization engine.
 * Wraps server-side mutations (velocity, teleports, effects, attributes, block changes, entity positions)
 * in Ping brackets and applies them to the player's simulation model only when the client confirms via Pong.
 */
public final class TransactionTracker {
    // Dedicated negative ID space to avoid colliding with vanilla keep-alive/server pings.
    public static final int ID_RANGE_START = -1_000_000_000;
    public static final int ID_RANGE_END = -2_000_000_000;

    public enum TransactionKind {
        GENERIC,
        PRE_MUTATION,
        POST_MUTATION,
        TELEPORT,
        VELOCITY,
        EFFECT,
        ABILITIES,
        BLOCK_CHANGE,
        ENTITY_POSITION
    }

    public record PendingTransaction(
            int id,
            long sentNanos,
            TransactionKind kind,
            @Nullable Runnable onConfirm
    ) {
    }

    public sealed interface PongResult permits
            PongResult.Confirmed,
            PongResult.NotStridePacket,
            PongResult.OutOfOrder,
            PongResult.UnknownOrDuplicate {
        record Confirmed(int id, long rttNanos, TransactionKind kind) implements PongResult {
        }

        record NotStridePacket(int id) implements PongResult {
        }

        record OutOfOrder(int expectedHeadId, int receivedId) implements PongResult {
        }

        record UnknownOrDuplicate(int id) implements PongResult {
        }
    }

    private final AtomicInteger nextId = new AtomicInteger(ID_RANGE_START);
    private final ConcurrentLinkedDeque<PendingTransaction> pendingQueue = new ConcurrentLinkedDeque<>();
    private final ConcurrentLinkedDeque<Runnable> deferredCallbacks = new ConcurrentLinkedDeque<>();
    private final Object sendLock = new Object();

    private final AtomicLong lastRttNanos = new AtomicLong(0L);
    private final AtomicLong smoothedRttNanos = new AtomicLong(0L);
    private final AtomicLong minRttNanos = new AtomicLong(Long.MAX_VALUE);
    private final AtomicLong maxRttNanos = new AtomicLong(0L);
    private volatile double jitterNanos = 0.0;

    private final @Nullable IntConsumer packetSender;

    public TransactionTracker(@Nullable IntConsumer packetSender) {
        this.packetSender = packetSender;
    }

    public static boolean isStridePingId(int id) {
        return id <= ID_RANGE_START && id > ID_RANGE_END;
    }

    /**
     * Enqueues a transaction and sends the corresponding Ping packet to the client.
     *
     * @return the assigned transaction ID
     */
    public int sendTransaction(TransactionKind kind, @Nullable Runnable onConfirm) {
        return sendTransaction(kind, System.nanoTime(), onConfirm);
    }

    public int sendTransaction(TransactionKind kind, long nowNanos, @Nullable Runnable onConfirm) {
        synchronized (sendLock) {
            int id = nextId.getAndUpdate(cur -> (cur - 1 <= ID_RANGE_END) ? ID_RANGE_START : cur - 1);
            pendingQueue.addLast(new PendingTransaction(id, nowNanos, kind, onConfirm));
            if (packetSender != null) {
                packetSender.accept(id);
            }
            return id;
        }
    }

    /**
     * Sends a pre/post Ping bracket around a packet emission action so the mutation is applied
     * strictly after the client confirms receiving the enclosed server state change.
     */
    public void sendBracketed(TransactionKind kind, Runnable emitServerPackets, Runnable applyOnConfirm) {
        synchronized (sendLock) {
            sendTransaction(TransactionKind.PRE_MUTATION, null);
            emitServerPackets.run();
            sendTransaction(kind, applyOnConfirm);
        }
    }

    /**
     * Handles an incoming Pong packet from the client.
     */
    public PongResult onPongReceived(int id, long nowNanos) {
        if (!isStridePingId(id)) {
            return new PongResult.NotStridePacket(id);
        }

        PendingTransaction head = pendingQueue.peekFirst();
        if (head == null) {
            return new PongResult.UnknownOrDuplicate(id);
        }

        if (head.id() == id) {
            PendingTransaction confirmed = pendingQueue.pollFirst();
            if (confirmed != null) {
                long rtt = Math.max(0L, nowNanos - confirmed.sentNanos());
                recordRtt(rtt);
                if (confirmed.onConfirm() != null) {
                    confirmed.onConfirm().run();
                }
                return new PongResult.Confirmed(id, rtt, confirmed.kind());
            }
        }

        // Check if client skipped an earlier pending transaction (TCP ordering violation / spoofed Pong).
        for (PendingTransaction tx : pendingQueue) {
            if (tx.id() == id) {
                // Drain up to the confirmed ID so state doesn't deadlock, while reporting the out-of-order anomaly.
                while (true) {
                    PendingTransaction polled = pendingQueue.pollFirst();
                    if (polled == null) {
                        break;
                    }
                    long rtt = Math.max(0L, nowNanos - polled.sentNanos());
                    recordRtt(rtt);
                    if (polled.onConfirm() != null) {
                        polled.onConfirm().run();
                    }
                    if (polled.id() == id) {
                        break;
                    }
                }
                return new PongResult.OutOfOrder(head.id(), id);
            }
        }

        return new PongResult.UnknownOrDuplicate(id);
    }

    private void recordRtt(long rttNanos) {
        long prev = lastRttNanos.getAndSet(rttNanos);
        long prevSmoothed = smoothedRttNanos.get();
        if (prevSmoothed == 0L) {
            smoothedRttNanos.set(rttNanos);
        } else {
            // EWMA with alpha = 0.25
            long next = (long) (prevSmoothed * 0.75 + rttNanos * 0.25);
            smoothedRttNanos.set(next);
        }
        if (prev > 0L) {
            double diff = Math.abs((double) (rttNanos - prev));
            jitterNanos = jitterNanos + (diff - jitterNanos) / 16.0;
        }
        minRttNanos.accumulateAndGet(rttNanos, Math::min);
        maxRttNanos.accumulateAndGet(rttNanos, Math::max);
    }

    public long getLastRttMs() {
        return lastRttNanos.get() / 1_000_000L;
    }

    public long getSmoothedRttMs() {
        return smoothedRttNanos.get() / 1_000_000L;
    }

    public double getJitterMs() {
        return jitterNanos / 1_000_000.0;
    }

    public long getMinRttMs() {
        long v = minRttNanos.get();
        return v == Long.MAX_VALUE ? 0L : v / 1_000_000L;
    }

    public long getMaxRttMs() {
        return maxRttNanos.get() / 1_000_000L;
    }

    public int getPendingCount() {
        return pendingQueue.size();
    }

    public long getOldestPendingAgeMs(long nowNanos) {
        PendingTransaction head = pendingQueue.peekFirst();
        if (head == null) {
            return 0L;
        }
        return Math.max(0L, (nowNanos - head.sentNanos()) / 1_000_000L);
    }

    /**
     * Queues a confirmation callback to be bound to the next tick-batched Ping (~20 Hz)
     * instead of emitting a separate Ping per entity move or block update packet.
     */
    public void enqueueDeferred(@Nullable Runnable onConfirm) {
        if (onConfirm != null) {
            deferredCallbacks.addLast(onConfirm);
        }
    }

    /**
     * Drains all deferred callbacks accumulated since the last tick and binds them to a single Ping.
     */
    public boolean flushDeferred(TransactionKind kind) {
        if (deferredCallbacks.isEmpty()) {
            return false;
        }
        List<Runnable> batch = new ArrayList<>();
        Runnable r;
        while ((r = deferredCallbacks.pollFirst()) != null) {
            batch.add(r);
        }
        if (batch.isEmpty()) {
            return false;
        }
        sendTransaction(kind, () -> {
            for (Runnable item : batch) {
                item.run();
            }
        });
        return true;
    }

    public void clear() {
        pendingQueue.clear();
        deferredCallbacks.clear();
    }
}
