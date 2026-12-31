package com.moakiee.ae2lt.packaged.logic;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PendingAmountsTest {
    @Test
    void partialDeliveryKeepsExactRemainderAndOtherKeysCanProgress() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 64);
        buffer.add("gold", 12);
        buffer.deliver(entry -> entry.key().equals("iron") ? 20 : entry.amount());
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", 44L)), buffer.snapshot());
    }

    @Test
    void fullInventoryOrPowerLossDoesNotDiscardOrDuplicateAmounts() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 64);
        for (int tick = 0; tick < 100; tick++) buffer.deliver(entry -> 0);
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", 64L)), buffer.snapshot());
        var delivered = new ArrayList<PendingAmounts.Entry<String>>();
        buffer.deliver(entry -> { delivered.add(entry); return entry.amount(); });
        buffer.deliver(entry -> fail("Already delivered quantity was replayed"));
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", 64L)), delivered);
        assertTrue(buffer.isEmpty());
    }

    @Test
    void laterSinkFailureDoesNotRestoreEarlierReceipts() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 64);
        buffer.add("gold", 12);
        assertThrows(IllegalStateException.class, () -> buffer.deliver(entry -> {
            if (entry.key().equals("gold")) throw new IllegalStateException("unavailable");
            return entry.amount();
        }));
        assertEquals(List.of(new PendingAmounts.Entry<>("gold", 12L)), buffer.snapshot());
    }

    @Test
    void combinedQuantitiesCannotOverflowLong() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", Long.MAX_VALUE);
        buffer.add("iron", Long.MAX_VALUE);
        buffer.add("iron", 7);
        BigInteger expected = BigInteger.valueOf(Long.MAX_VALUE).multiply(BigInteger.TWO).add(BigInteger.valueOf(7));
        assertEquals(expected, total(buffer));
        buffer.deliver(entry -> 1);
        assertEquals(expected.subtract(BigInteger.ONE), total(buffer));
        buffer.deliver(PendingAmounts.Entry::amount);
        assertTrue(buffer.isEmpty());
    }

    @Test
    void synchronousCallbackCannotOfferTheCurrentChunkTwice() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 12);
        buffer.add("gold", 3);
        var offered = new ArrayList<PendingAmounts.Entry<String>>();
        buffer.deliver(entry -> {
            offered.add(entry);
            buffer.deliver(nested -> { offered.add(nested); return 0; });
            return Math.min(entry.amount(), 5);
        });
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", 12), new PendingAmounts.Entry<>("gold", 3)), offered);
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", 7)), buffer.snapshot());
        buffer.deliver(PendingAmounts.Entry::amount);
        assertTrue(buffer.isEmpty());
    }

    @Test
    void partiallyDeliveredHeadDoesNotAbsorbNewTailAmounts() {
        var buffer = new PendingAmounts<String>();
        long max = Long.MAX_VALUE;
        buffer.add("iron", max);
        buffer.add("iron", max - 4);
        buffer.deliver(entry -> 11);
        buffer.add("iron", 7);
        buffer.add("iron", max);
        buffer.add("gold", 9);
        assertEquals(List.of(max - 11, max, max, 3L, 9L),
                buffer.snapshot().stream().map(PendingAmounts.Entry::amount).toList());
        buffer.deliver(entry -> entry.amount() == max ? 2 : entry.amount());
        assertEquals(List.of(max - 2, max, 3L),
                buffer.snapshot().stream().map(PendingAmounts.Entry::amount).toList());
        buffer.deliver(PendingAmounts.Entry::amount);
        assertTrue(buffer.isEmpty());
    }

    @Test
    void invalidReceiptsCannotChangeStoredAmounts() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 10);
        assertThrows(IllegalStateException.class, () -> buffer.deliver(entry -> 11));
        assertThrows(IllegalStateException.class, () -> buffer.deliver(entry -> -1));
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", 10L)), buffer.snapshot());
    }

    @Test
    void snapshotRestoresAllOverflowChunksInOrder() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", Long.MAX_VALUE);
        buffer.add("iron", 8);
        buffer.add("gold", 12);
        var restored = new PendingAmounts<String>();
        buffer.snapshot().forEach(entry -> restored.add(entry.key(), entry.amount()));
        assertEquals(buffer.snapshot(), restored.snapshot());
        restored.clear();
        assertTrue(restored.isEmpty());
        assertFalse(buffer.isEmpty());
    }

    @Test
    void newProductsDuringAReceiptWaitForTheNextPass() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 7);
        buffer.add("gold", 9);
        var offered = new ArrayList<String>();
        buffer.deliver(entry -> {
            offered.add(entry.key());
            if (entry.key().equals("iron")) {
                buffer.add("iron", 5);
                buffer.add("redstone", 4);
                buffer.add("gold", 2);
                buffer.deliver(nested -> fail("recursive delivery"));
                // The in-flight 7 iron awaits its receipt and stays out of refundable snapshots.
                assertEquals(BigInteger.valueOf(20), total(buffer));
            }
            return entry.amount();
        });
        assertEquals(List.of("iron", "gold"), offered);
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", 5),
                new PendingAmounts.Entry<>("redstone", 4),
                new PendingAmounts.Entry<>("gold", 2)), buffer.snapshot());
        buffer.deliver(PendingAmounts.Entry::amount);
        assertTrue(buffer.isEmpty());
    }

    @Test
    void acceptingTheOldHeadCannotDiscardANewAmountForTheSameKey() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 6);
        int[] offers = {0};
        buffer.deliver(entry -> {
            assertEquals(1, ++offers[0], "New quantities must wait even when the sum overflows");
            buffer.add("iron", Long.MAX_VALUE);
            return entry.amount();
        });
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", Long.MAX_VALUE)), buffer.snapshot());
    }

    @Test
    void laterFailureStillRetainsNewProductsAndConfirmedPartialReceipts() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 10);
        buffer.add("gold", 2);
        assertThrows(IllegalArgumentException.class, () -> buffer.deliver(entry -> {
            buffer.add("iron", 3);
            if (entry.key().equals("gold")) throw new IllegalArgumentException("machine stopped");
            return 5;
        }));
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", 11),
                new PendingAmounts.Entry<>("gold", 2)), buffer.snapshot());
        buffer.deliver(PendingAmounts.Entry::amount);
        assertTrue(buffer.isEmpty());
    }

    @Test
    void replacementDuringDeliveryDoesNotReplayOldEntriesOrDiscardNewOnes() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 3);
        buffer.add("gold", 4);
        buffer.deliver(entry -> {
            buffer.add("before-clear", 2);
            buffer.clear();
            assertTrue(buffer.isEmpty());
            buffer.add("after-clear", 7);
            assertFalse(buffer.isEmpty());
            assertEquals(List.of(new PendingAmounts.Entry<>("after-clear", 7)), buffer.snapshot());
            return 1;
        });
        assertEquals(List.of(new PendingAmounts.Entry<>("after-clear", 7)), buffer.snapshot());
    }

    @Test
    void inFlightChunkIsExcludedFromSnapshotDuringCallback() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", 9);
        buffer.add("gold", 5);
        var seenDuringCallback = new ArrayList<PendingAmounts.Entry<String>>();
        buffer.deliver(entry -> {
            if (entry.key().equals("iron")) {
                seenDuringCallback.addAll(buffer.snapshot());
                return 4;
            }
            return 0;
        });
        assertEquals(List.of(new PendingAmounts.Entry<>("gold", 5)), seenDuringCallback,
                "in-flight output must be separated from refundable snapshot until receipt returns");
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", 5), new PendingAmounts.Entry<>("gold", 5)),
                buffer.snapshot());
    }

    @Test
    void removalDuringOutputDeliverySettlesOnlyUnacceptedRemainderOnce() {
        for (long accepted : new long[]{9, 4, 0}) {
            var buffer = new PendingAmounts<String>();
            buffer.add("iron", 9);
            buffer.add("gold", 5);
            var immediateDrops = new ArrayList<PendingAmounts.Entry<String>>();
            var deferredDrops = new ArrayList<PendingAmounts.Entry<String>>();
            var offeredKeys = new ArrayList<String>();
            buffer.deliver(entry -> {
                offeredKeys.add(entry.key());
                buffer.add("emerald", 3);
                immediateDrops.addAll(buffer.drainForRemoval((k, v) -> deferredDrops.add(new PendingAmounts.Entry<>(k, v))));
                // Duplicate drain or clearContent must not duplicate or cancel deferred settlement.
                assertTrue(buffer.drainForRemoval((k, v) -> deferredDrops.add(new PendingAmounts.Entry<>(k, v))).isEmpty());
                buffer.clear();
                return accepted;
            });
            assertEquals(List.of("iron"), offeredKeys, "already drained outputs must not be offered again");
            assertEquals(List.of(new PendingAmounts.Entry<>("gold", 5), new PendingAmounts.Entry<>("emerald", 3)),
                    immediateDrops);
            long deferredIron = deferredDrops.stream().filter(e -> e.key().equals("iron"))
                    .mapToLong(PendingAmounts.Entry::amount).sum();
            assertEquals(9 - accepted, deferredIron);
            assertEquals(9, accepted + deferredIron);
            assertTrue(buffer.isEmpty());
            assertTrue(buffer.snapshot().isEmpty());
        }
    }

    @Test
    void removalDuringUnknownOutputReceiptDoesNotRefundInFlight() {
        for (boolean throwFailure : new boolean[]{true, false}) {
            var buffer = new PendingAmounts<String>();
            buffer.add("iron", 9);
            buffer.add("gold", 5);
            var immediateDrops = new ArrayList<PendingAmounts.Entry<String>>();
            var deferredDrops = new ArrayList<PendingAmounts.Entry<String>>();
            assertThrows(IllegalStateException.class, () -> buffer.deliver(entry -> {
                immediateDrops.addAll(buffer.drainForRemoval((k, v) -> deferredDrops.add(new PendingAmounts.Entry<>(k, v))));
                if (throwFailure) throw new IllegalStateException("unknown output receipt");
                return -1;
            }));
            assertEquals(List.of(new PendingAmounts.Entry<>("gold", 5)), immediateDrops);
            assertTrue(deferredDrops.isEmpty());
            assertTrue(buffer.isEmpty());
        }
    }

    @Test
    void multiChunkInFlightPreservesOverflowStructureOnPartialReceipt() {
        var buffer = new PendingAmounts<String>();
        buffer.add("iron", Long.MAX_VALUE);
        buffer.add("iron", Long.MAX_VALUE);
        buffer.add("iron", 11);
        var seenInCallback = new ArrayList<PendingAmounts.Entry<String>>();
        buffer.deliver(entry -> {
            seenInCallback.addAll(buffer.snapshot());
            return 4;
        });
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", Long.MAX_VALUE), new PendingAmounts.Entry<>("iron", 11)),
                seenInCallback);
        assertEquals(List.of(new PendingAmounts.Entry<>("iron", Long.MAX_VALUE - 4),
                        new PendingAmounts.Entry<>("iron", Long.MAX_VALUE),
                        new PendingAmounts.Entry<>("iron", 11)),
                buffer.snapshot());
    }

    private BigInteger total(PendingAmounts<String> buffer) {
        return buffer.snapshot().stream().map(entry -> BigInteger.valueOf(entry.amount()))
                .reduce(BigInteger.ZERO, BigInteger::add);
    }
}
