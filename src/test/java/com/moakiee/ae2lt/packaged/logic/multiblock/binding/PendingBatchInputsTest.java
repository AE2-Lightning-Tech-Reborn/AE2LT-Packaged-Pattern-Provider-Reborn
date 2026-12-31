package com.moakiee.ae2lt.packaged.logic.multiblock.binding;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class PendingBatchInputsTest {
    private static class TestKey extends AEKey {
        public AEKeyType getType() { return null; }
        public AEKey dropSecondary() { return this; }
        public Object getPrimaryKey() { return getId(); }
        public ResourceLocation getId() { return ResourceLocation.fromNamespaceAndPath("review", "input"); }
        public boolean hasComponents() { return false; }
        protected Component computeDisplayName() { return Component.literal("review"); }
        public CompoundTag toTag(HolderLookup.Provider registries) { return new CompoundTag(); }
        public void writeToPacket(RegistryFriendlyByteBuf out) {}
        public void addDrops(long amount, List<ItemStack> drops, Level level, BlockPos pos) {}
        public boolean isTagged(TagKey<?> tag) { return false; }
    }

    @Test
    void failedBatchReceiptMustNotReplayAlreadyInsertedMaterialsOnTheNextTick() {
        var queue = new PendingBatchInputs();
        queue.adopt(List.of(new PendingBatchInputs.Delivery(
                ResourceLocation.fromNamespaceAndPath("ae2ltpp", "mekmm"),
                ResourceLocation.fromNamespaceAndPath("minecraft", "overworld"),
                BlockPos.ZERO, Direction.NORTH,
                ResourceLocation.fromNamespaceAndPath("minecraft", "barrel"),
                new GenericStack(new TestKey(), 10))));
        var machine = new AtomicLong();
        assertThrows(IllegalStateException.class, () -> queue.deliver(d -> {
            machine.addAndGet(d.stack().amount());
            throw new IllegalStateException("accepted input, callback threw before receipt");
        }));
        long queuedAfterFailure = queue.snapshot().stream().mapToLong(d -> d.stack().amount()).sum();
        queue.deliver(d -> { machine.addAndGet(d.stack().amount()); return d.stack().amount(); });
        System.out.println("REVIEW_BATCH_REPLAY paid=10 queuedAfterFailure=" + queuedAfterFailure
                + " machineAfterRetry=" + machine.get());
        assertEquals(10, machine.get(), "already accepted input must not be replayed by tick retry");
    }

    private PendingBatchInputs.Delivery delivery(long amount, int x) {
        return new PendingBatchInputs.Delivery(
                ResourceLocation.fromNamespaceAndPath("ae2ltpp", "mekmm"),
                ResourceLocation.fromNamespaceAndPath("minecraft", "overworld"),
                new BlockPos(x, 0, 0), Direction.NORTH,
                ResourceLocation.fromNamespaceAndPath("minecraft", "barrel"),
                new GenericStack(new TestKey(), amount));
    }

    @Test
    void failureKeepsEarlierPartialReceiptsAndTheUnvisitedTail() {
        var queue = new PendingBatchInputs();
        queue.adopt(List.of(delivery(10, 0), delivery(5, 1), delivery(8, 2)));
        var machine = new AtomicLong();
        assertThrows(IllegalStateException.class, () -> queue.deliver(d -> {
            if (d.pos().getX() == 0) { machine.addAndGet(3); return 3; }
            machine.addAndGet(d.stack().amount());
            throw new IllegalStateException("accepted second input before throwing");
        }));
        assertEquals(List.of(7L, 8L), queue.snapshot().stream().map(d -> d.stack().amount()).toList());
        queue.deliver(d -> { machine.addAndGet(d.stack().amount()); return d.stack().amount(); });
        assertEquals(23, machine.get());
        assertFalse(queue.hasPending());
    }

    @Test
    void invalidReceiptsCannotBeRetriedOrIncludedInDrops() {
        for (long receipt : new long[] {-1, 11}) {
            var queue = new PendingBatchInputs();
            queue.adopt(List.of(delivery(10, 0)));
            assertThrows(IllegalStateException.class, () -> queue.deliver(d -> receipt));
            assertTrue(queue.snapshot().isEmpty());
            queue.deliver(d -> { fail("unknown input cannot be retried"); return 0; });
        }
    }

    @Test
    void synchronousPortCallbackCannotRetryAnUnsettledDelivery() {
        var queue = new PendingBatchInputs();
        queue.adopt(List.of(delivery(10, 0), delivery(4, 1)));
        var nestedOffers = new AtomicLong();
        queue.deliver(d -> {
            queue.deliver(nested -> { nestedOffers.addAndGet(nested.stack().amount()); return 0; });
            return Math.min(4, d.stack().amount());
        });
        assertEquals(0, nestedOffers.get());
        assertEquals(6, queue.snapshot().getFirst().stack().amount());
        queue.deliver(d -> d.stack().amount());
        assertFalse(queue.hasPending());
    }

    @Test
    void clearingDuringDeliveryRetiresTheOldReceiptAndUnvisitedTail() {
        for (long receipt : new long[]{0, 4, 10}) {
            var queue = new PendingBatchInputs();
            var first = delivery(10, 0);
            var replacement = delivery(8, 1);
            queue.adopt(List.of(first, delivery(5, 2)));
            queue.deliver(d -> {
                assertSame(first, d, "Retired tail cannot reach the next machine");
                queue.clear();
                queue.adopt(List.of(replacement));
                return receipt;
            });
            assertEquals(List.of(replacement), queue.snapshot());
            queue.deliver(d -> d.stack().amount());
            assertFalse(queue.hasPending());
        }
    }

    @Test
    void replacementCannotMaskFailureOrLoseTheNewInput() {
        var queue = new PendingBatchInputs();
        var replacement = delivery(8, 1);
        queue.adopt(List.of(delivery(10, 0)));
        var error = new IllegalStateException("machine failure after replacement");
        assertSame(error, assertThrows(IllegalStateException.class, () -> queue.deliver(d -> {
            queue.clear();
            queue.adopt(List.of(replacement));
            throw error;
        })));
        assertEquals(List.of(replacement), queue.snapshot());
    }

    @Test
    void confirmedRejectionAndPartialAcceptanceRemainRetryable() {
        var queue = new PendingBatchInputs();
        queue.adopt(List.of(delivery(10, 0)));
        queue.deliver(d -> 0);
        assertEquals(10, queue.snapshot().getFirst().stack().amount());
        queue.deliver(d -> 4);
        assertEquals(6, queue.snapshot().getFirst().stack().amount());
        queue.deliver(d -> 6);
        assertFalse(queue.hasPending());
    }

    @Test
    void exactReceiptsFindTheTightestPortWithoutExtraProbesWhenCapacityIsInsufficient() {
        var ports = List.of(delivery(3, 0), delivery(7, 1));
        for (int left = 0; left <= 64; left++) for (int right = 0; right <= 64; right++) {
            long[] room = {left * 3L + 2, right * 7L + 6}; // fractional copies must stay in the CPU
            var probes = new java.util.concurrent.atomic.AtomicInteger();
            int accepted = PendingBatchInputs.fittingByReceipt(ports, 64, d -> Long.MAX_VALUE, d -> {
                probes.incrementAndGet();
                return Math.min(d.stack().amount(), room[d.pos().getX()]);
            });
            int expected = 0;
            for (int n = 1; n <= 64; n++) {
                if (n * 3L <= room[0] && n * 7L <= room[1]) expected = n;
            }
            assertEquals(expected, accepted);
            assertTrue(probes.get() <= 2, "full, partial and blocked ports all need at most one probe per port");
            assertEquals(3, ports.get(0).stack().amount());
            assertEquals(7, ports.get(1).stack().amount());
        }
    }

    @Test
    void exactReceiptBoundsAvoidLongOverflowAndIntTruncation() {
        var large = List.of(delivery(Long.MAX_VALUE / 3, 0));
        assertEquals(3, PendingBatchInputs.fittingByReceipt(large, 64, d -> Long.MAX_VALUE, d -> d.stack().amount()));
        assertEquals(0, PendingBatchInputs.fittingByReceipt(large, 64, d -> Integer.MAX_VALUE,
                d -> { throw new AssertionError("unrepresentable input must not be probed"); }));
        var intPort = List.of(delivery(Integer.MAX_VALUE / 4L, 0));
        assertEquals(4, PendingBatchInputs.fittingByReceipt(intPort, 64, d -> Integer.MAX_VALUE, d -> d.stack().amount()));
        assertEquals(0, PendingBatchInputs.fittingByReceipt(intPort, 0, d -> { throw new AssertionError(); },
                d -> { throw new AssertionError(); }));
    }

    @Test
    void invalidSimulationReceiptsDoNotAcquireOwnership() {
        var ports = List.of(delivery(2, 0));
        for (long receipt : new long[]{-1, 129}) {
            assertThrows(IllegalStateException.class,
                    () -> PendingBatchInputs.fittingByReceipt(ports, 64, d -> Long.MAX_VALUE, d -> receipt));
        }
        assertEquals(2, ports.getFirst().stack().amount());
    }

    @Test
    void inFlightDeliveryIsExcludedFromSnapshotDuringCallback() {
        var queue = new PendingBatchInputs();
        var first = delivery(9, 0);
        var second = delivery(5, 1);
        queue.adopt(List.of(first, second));
        var seenDuringCallback = new java.util.ArrayList<PendingBatchInputs.Delivery>();
        queue.deliver(d -> {
            if (d.pos().getX() == 0) {
                seenDuringCallback.addAll(queue.snapshot());
                return 4;
            }
            return 0;
        });
        assertEquals(List.of(second), seenDuringCallback,
                "in-flight delivery must be separated from refundable snapshot until receipt returns");
        assertEquals(List.of(first.withAmount(5), second), queue.snapshot());
    }

    @Test
    void removalDuringReceiptSettlesOnlyUnacceptedRemainderOnceAcrossAllReceipts() {
        for (long accepted : new long[]{9, 4, 0}) {
            var queue = new PendingBatchInputs();
            var first = delivery(9, 0);
            var second = delivery(5, 1);
            var third = delivery(3, 2);
            queue.adopt(List.of(first, second, third));
            var immediateDrops = new java.util.ArrayList<PendingBatchInputs.Delivery>();
            var deferredDrops = new java.util.ArrayList<GenericStack>();
            var visitedPorts = new java.util.ArrayList<Integer>();
            queue.deliver(d -> {
                visitedPorts.add(d.pos().getX());
                immediateDrops.addAll(queue.drainForRemoval(deferredDrops::add));
                // Repeated removal drain or clearContent must not duplicate or cancel deferred settlement.
                assertTrue(queue.drainForRemoval(deferredDrops::add).isEmpty());
                queue.clear();
                return accepted;
            });
            assertEquals(List.of(0), visitedPorts, "unvisited ports already drained for removal must not be visited");
            assertEquals(List.of(second, third), immediateDrops, "unvisited ports must each be refunded once");
            long deferredTotal = deferredDrops.stream().mapToLong(GenericStack::amount).sum();
            assertEquals(9 - accepted, deferredTotal,
                    "deferred settlement must refund exactly unaccepted remainder for accepted=" + accepted);
            assertEquals(9, accepted + deferredTotal);
            assertFalse(queue.hasPending());
            assertTrue(queue.snapshot().isEmpty());
        }
    }

    @Test
    void removalDuringUnknownReceiptNeverRefundsInFlightInput() {
        for (boolean throwFailure : new boolean[]{true, false}) {
            var queue = new PendingBatchInputs();
            var first = delivery(9, 0);
            var second = delivery(5, 1);
            queue.adopt(List.of(first, second));
            var immediateDrops = new java.util.ArrayList<PendingBatchInputs.Delivery>();
            var deferredDrops = new java.util.ArrayList<GenericStack>();
            assertThrows(IllegalStateException.class, () -> queue.deliver(d -> {
                immediateDrops.addAll(queue.drainForRemoval(deferredDrops::add));
                if (throwFailure) throw new IllegalStateException("unknown delivery state");
                return 10; // invalid receipt
            }));
            assertEquals(List.of(second), immediateDrops);
            assertTrue(deferredDrops.isEmpty(), "unknown receipt must not be refunded into removal settlement");
            assertFalse(queue.hasPending());
            assertTrue(queue.snapshot().isEmpty());
        }
    }

    @Test
    void removalAfterQueueReplacementDuringCallbackOnlyDrainsReplacement() {
        var queue = new PendingBatchInputs();
        var oldFirst = delivery(9, 0);
        var replacement = delivery(6, 1);
        queue.adopt(List.of(oldFirst));
        var immediateDrops = new java.util.ArrayList<PendingBatchInputs.Delivery>();
        var deferredDrops = new java.util.ArrayList<GenericStack>();
        queue.deliver(d -> {
            queue.clear();
            queue.adopt(List.of(replacement));
            immediateDrops.addAll(queue.drainForRemoval(deferredDrops::add));
            return 0;
        });
        assertEquals(List.of(replacement), immediateDrops);
        assertTrue(deferredDrops.isEmpty(), "retired in-flight delivery must not settle after replacement");
        assertFalse(queue.hasPending());
    }
}
