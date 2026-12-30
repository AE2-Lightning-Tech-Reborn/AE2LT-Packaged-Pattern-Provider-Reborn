package com.moakiee.ae2lt.packaged.logic.multiblock.binding;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.ToLongFunction;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchPlan;
import com.moakiee.ae2lt.packaged.logic.multiblock.InputBatchCraftingAdapter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;

/** One accepted physical batch. Every undelivered port input remains owned by PP until inserted. */
public final class PendingBatchInputs {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PendingBatchInputs.class);
    public record Delivery(ResourceLocation adapter, ResourceLocation dimension, BlockPos pos,
                           Direction face, ResourceLocation block, GenericStack stack) {
        public Delivery {
            pos = pos.immutable();
        }

        public Delivery withAmount(long amount) {
            return new Delivery(adapter, dimension, pos, face, block, new GenericStack(stack.what(), amount));
        }
    }

    private record Port(ResourceLocation dimension, BlockPos pos) {}

    private List<Delivery> pending = new ArrayList<>();
    private boolean delivering;

    /** Only independent, single-input ports are safe to probe together without a shadow inventory. */
    public static List<Delivery> prepare(DispatchPlan plan, InputBatchCraftingAdapter adapter) {
        if (plan == null || plan.onCommit() != null || plan.targets().isEmpty()) return List.of();
        int count = plan.targets().size();
        var result = new ArrayList<Delivery>(count);
        // A single port needs no index. Two ports need only one comparison.
        var ports = count > 2 ? HashSet.<Port>newHashSet(count) : null;
        for (var target : plan.targets()) {
            if (target.stacks().size() != 1 || target.face() == null
                    || target.stacks().getFirst().amount() <= 0) return List.of();
            var dimension = target.level().dimension().location();
            // Different faces can expose the same tank/inventory, so deduplicate by block position.
            if (ports != null) {
                if (!ports.add(new Port(dimension, target.pos().immutable()))) return List.of();
            } else if (!result.isEmpty()) {
                var first = result.getFirst();
                if (first.dimension().equals(dimension) && first.pos().equals(target.pos())) return List.of();
            }
            result.add(new Delivery(adapter.batchAdapterId(), dimension, target.pos(), target.face(),
                    BuiltInRegistries.BLOCK.getKey(target.level().getBlockState(target.pos()).getBlock()),
                    target.stacks().getFirst()));
        }
        return List.copyOf(result);
    }

    public static List<Delivery> scale(List<Delivery> oneCopy, int copies) {
        var result = new ArrayList<Delivery>(oneCopy.size());
        for (var delivery : oneCopy) {
            result.add(delivery.withAmount(Math.multiplyExact(delivery.stack().amount(), copies)));
        }
        return List.copyOf(result);
    }

    /**
     * Each independent port reports its exact accepted prefix, so even a full port takes one probe.
     * This is only for adapters explicitly promising quantity-preserving partial SIMULATE receipts.
     * It neither adopts inputs nor changes the borrowed one-copy deliveries.
     */
    public static int fittingByReceipt(List<Delivery> oneCopy, int maximum,
                                      ToLongFunction<Delivery> amountLimit, ToLongFunction<Delivery> simulate) {
        int copies = Math.min(BatchCopies.MAX_PER_LANE, Math.max(0, maximum));
        if (copies == 0 || oneCopy.isEmpty()) return 0;
        for (var delivery : oneCopy) {
            long amount = delivery.stack().amount();
            if (amount <= 0) return 0;
            long limit = Math.max(0, amountLimit.applyAsLong(delivery));
            copies = (int) Math.min(copies, limit / amount);
            if (copies == 0) return 0;
            // limit / amount above bounds this product without exceptions or truncation.
            long offered = amount * copies;
            long accepted = simulate.applyAsLong(copies == 1 ? delivery : delivery.withAmount(offered));
            if (accepted < 0 || accepted > offered) {
                throw new IllegalStateException("Invalid simulated batch receipt: " + accepted);
            }
            copies = (int) (accepted / amount);
            if (copies == 0) return 0;
        }
        return copies;
    }

    public void adopt(List<Delivery> deliveries) {
        if (hasPending() || deliveries.isEmpty()) throw new IllegalStateException("batch input ownership conflict");
        pending.addAll(deliveries);
    }

    /** Update each accepted amount before visiting the next port; never discard an unvisited tail. */
    public void deliver(ToLongFunction<Delivery> sink) {
        // A synchronous machine callback must not retry the in-flight input.
        if (delivering || pending.isEmpty()) return;
        delivering = true;
        try {
            deliverPending(sink);
        } finally {
            delivering = false;
        }
    }

    private void deliverPending(ToLongFunction<Delivery> sink) {
        var batch = pending;
        var iterator = batch.listIterator();
        while (iterator.hasNext()) {
            var delivery = iterator.next();
            long amount = delivery.stack().amount();
            long accepted;
            try {
                accepted = sink.applyAsLong(delivery);
                if (accepted < 0 || accepted > amount) {
                    throw new IllegalStateException("Invalid batch insertion receipt: " + accepted);
                }
            } catch (RuntimeException | LinkageError failure) {
                // The attempted input may already be in the machine. Never replay it or
                // include it in drops/persistence as a known undelivered input. Unvisited
                // deliveries remain pending, as do earlier confirmed partial receipts.
                iterator.remove();
                LOG.error("Batch input ownership is unknown at {} for {} x{}; removed from automatic retry and refund",
                        delivery.pos(), delivery.stack().what(), amount, failure);
                throw failure;
            }
            // A callback can clear the provider or load another batch. Its new inputs
            // have no relationship to this receipt, even if the deliveries compare equal.
            if (batch != pending) return;
            if (accepted == amount) iterator.remove();
            else if (accepted > 0) iterator.set(delivery.withAmount(amount - accepted));
        }
    }

    public ListTag writeToNBT(HolderLookup.Provider registries) {
        var list = new ListTag();
        for (var delivery : pending) {
            var tag = new CompoundTag();
            tag.putString("adapter", delivery.adapter().toString());
            tag.putString("dimension", delivery.dimension().toString());
            tag.putLong("pos", delivery.pos().asLong());
            tag.putInt("face", delivery.face().get3DDataValue());
            tag.putString("block", delivery.block().toString());
            tag.put("stack", GenericStack.writeTag(registries, delivery.stack()));
            list.add(tag);
        }
        return list;
    }

    public void readFromNBT(ListTag list, HolderLookup.Provider registries) {
        clear();
        for (var entry : list) {
            if (!(entry instanceof CompoundTag tag)) continue;
            var stack = GenericStack.readTag(registries, tag.getCompound("stack"));
            if (stack == null || stack.amount() <= 0) continue;
            pending.add(new Delivery(ResourceLocation.parse(tag.getString("adapter")),
                    ResourceLocation.parse(tag.getString("dimension")), BlockPos.of(tag.getLong("pos")),
                    Direction.from3DDataValue(tag.getInt("face")),
                    ResourceLocation.parse(tag.getString("block")), stack));
        }
    }

    public List<Delivery> snapshot() { return List.copyOf(pending); }
    public boolean hasPending() { return !pending.isEmpty(); }
    public void clear() {
        // Retire the in-flight iterator without invalidating its exception path.
        if (delivering) pending = new ArrayList<>();
        else pending.clear();
    }
}
