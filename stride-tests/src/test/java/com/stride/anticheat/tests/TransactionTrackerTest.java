package com.stride.anticheat.tests;

import com.stride.anticheat.core.sync.TransactionTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

final class TransactionTrackerTest {

    @Test
    void testBracketedMutationAppliesStrictlyOnPongWith300msLatency() {
        List<Integer> sentIds = new ArrayList<>();
        TransactionTracker tracker = new TransactionTracker(sentIds::add);

        AtomicBoolean velocityApplied = new AtomicBoolean(false);
        long t0 = 1_000_000_000L;

        int preId = tracker.sendTransaction(TransactionTracker.TransactionKind.PRE_MUTATION, t0, null);
        int postId = tracker.sendTransaction(TransactionTracker.TransactionKind.VELOCITY, t0 + 1_000L, () -> velocityApplied.set(true));

        assertEquals(2, sentIds.size());
        assertEquals(2, tracker.getPendingCount());
        assertFalse(velocityApplied.get(), "Mutation must NOT apply before client confirms Pong");

        // Confirm pre-ping after 300ms
        var res1 = tracker.onPongReceived(preId, t0 + 300_000_000L);
        assertInstanceOf(TransactionTracker.PongResult.Confirmed.class, res1);
        assertFalse(velocityApplied.get());

        // Confirm post-ping after 310ms
        var res2 = tracker.onPongReceived(postId, t0 + 1_000L + 310_000_000L);
        assertInstanceOf(TransactionTracker.PongResult.Confirmed.class, res2);
        assertTrue(velocityApplied.get(), "Mutation must apply once post-ping is confirmed");
        assertEquals(0, tracker.getPendingCount());
        assertEquals(310L, tracker.getLastRttMs());
        assertTrue(tracker.getSmoothedRttMs() >= 300L);
        assertTrue(tracker.getJitterMs() > 0.0);
    }

    @Test
    void testOutOfOrderUnknownAndVanillaPingHandling() {
        TransactionTracker tracker = new TransactionTracker(null);
        long t0 = 5_000_000_000L;

        int id1 = tracker.sendTransaction(TransactionTracker.TransactionKind.GENERIC, t0, null);
        int id2 = tracker.sendTransaction(TransactionTracker.TransactionKind.TELEPORT, t0 + 10_000L, null);

        // Non-Stride ping ID should be ignored
        assertInstanceOf(TransactionTracker.PongResult.NotStridePacket.class, tracker.onPongReceived(12345, t0 + 1_000_000L));

        // Client skips id1 and sends id2 -> flagged as OutOfOrder, queue drains cleanly without deadlock
        var ooo = tracker.onPongReceived(id2, t0 + 50_000_000L);
        assertInstanceOf(TransactionTracker.PongResult.OutOfOrder.class, ooo);
        assertEquals(0, tracker.getPendingCount());

        // Replaying id1 afterwards -> UnknownOrDuplicate
        assertInstanceOf(TransactionTracker.PongResult.UnknownOrDuplicate.class, tracker.onPongReceived(id1, t0 + 60_000_000L));
    }
}
