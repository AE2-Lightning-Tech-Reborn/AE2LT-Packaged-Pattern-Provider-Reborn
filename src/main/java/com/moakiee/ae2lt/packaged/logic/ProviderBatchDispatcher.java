package com.moakiee.ae2lt.packaged.logic;

import java.util.List;
import java.util.Set;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.KeyCounter;

import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.item.AdapterIds;
import com.moakiee.ae2lt.packaged.logic.ProviderLanes.LaneEnv;
import com.moakiee.ae2lt.packaged.logic.multiblock.InputBatchCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.LinearVirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapterRegistry;
import com.moakiee.ae2lt.packaged.logic.multiblock.UnboundedVirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BatchCopies;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCooldownTable;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneRateLimiter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantDispatch;
import com.moakiee.ae2lt.packaged.patternprovider.PatternProviderPowerCost;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ReturnMode;

/** Shares per-lane budgets between single virtual pushes and CPU batches. */
final class ProviderBatchDispatcher {
    private static final int VIRTUAL_PUSH_CAP_PER_LANE_PER_TICK = 64;
    private final PackagedPatternProviderLogic provider;
    private final PackagedPatternProviderBlockEntity host;
    private final ProviderLanes lanes;
    private final LaneCooldownTable cooldownTable;
    private final ProviderOutputDelivery outputs;
    private final IActionSource source;
    private final LaneRateLimiter virtualPushLimiter = new LaneRateLimiter(VIRTUAL_PUSH_CAP_PER_LANE_PER_TICK);
    private final LaneRateLimiter inputBatchLimiter = new LaneRateLimiter(BatchCopies.MAX_PER_LANE);
    private final PendingBatchInputs pendingInputs;

    ProviderBatchDispatcher(
            PackagedPatternProviderLogic provider,
            ProviderLanes lanes,
            LaneCooldownTable cooldownTable,
            PendingBatchInputs pendingInputs,
            ProviderOutputDelivery outputs,
            IActionSource source
    ) {
        this.provider = provider;
        this.host = provider.packagedHost();
        this.lanes = lanes;
        this.cooldownTable = cooldownTable;
        this.pendingInputs = pendingInputs;
        this.outputs = outputs;
        this.source = source;
    }

    void clearLimits() {
        virtualPushLimiter.clear();
        inputBatchLimiter.clear();
    }

    void pruneLimits(Set<LaneKey> active) {
        virtualPushLimiter.retainAll(active);
        inputBatchLimiter.retainAll(active);
    }

    long capacity(ServerLevel level, PatternBinding binding, long tick) {
        long capacity = 0;
        boolean ordinary = false;
        for (var candidate : binding.candidates()) {
            if (candidate.mode() == BindingMode.VIRTUAL && candidate.adapter() instanceof LinearVirtualCraftingAdapter) {
                if (candidate.adapter() instanceof UnboundedVirtualCraftingAdapter) {
                    return Long.MAX_VALUE;
                }
                capacity += virtualPushLimiter.remaining(candidate.lane(), tick);
            } else if (candidate.mode() == BindingMode.REAL && candidate.adapter() instanceof InputBatchCraftingAdapter) {
                var env = lanes.resolve(level, candidate);
                if (env != null && cooldownTable.isReady(candidate.lane(), tick)) {
                    if (candidate.adapter().canDispatch(env.level(), env.pos(), candidate.handle())) {
                        capacity += inputBatchLimiter.remaining(candidate.lane(), tick);
                    } else {
                        cooldownTable.recordFailure(candidate.lane(), tick);
                    }
                }
            } else {
                ordinary = true;
            }
        }
        return Math.max(capacity, ordinary ? 1 : 0);
    }

    record BatchOffer(
            ServerLevel level,
            long tick,
            IPatternDetails pattern,
            KeyCounter[] template,
            IGrid grid,
            double unitCost
    ) {
        boolean canAfford(long copies) {
            return PatternProviderPowerCost.canAfford(grid, unitCost * copies);
        }
    }

    long dispatch(BatchOffer offer, PatternBinding binding, long maxCraft) {
        long remaining = maxCraft;
        try {
            for (var candidate : binding.candidates()) {
                if (remaining == 0 || pendingInputs.hasPending()) {
                    break;
                }
                var env = lanes.resolve(offer.level(), candidate);
                if (env == null) {
                    continue;
                }

                long accepted = switch (candidate.mode()) {
                    case VIRTUAL -> acceptVirtualBatch(offer, candidate, env, remaining);
                    case REAL -> acceptPhysicalBatch(offer, candidate, env, remaining);
                };
                if (accepted > 0) {
                    // The queue owns these copies before any external callback can fail.
                    remaining -= accepted;
                    provider.finishPush(offer.level(), offer.pattern(), offer.grid(), offer.unitCost() * accepted);
                }
            }
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Batch stopped after accepting %d copies: %s", maxCraft - remaining, failure);
        }
        return remaining;
    }

    private long acceptVirtualBatch(BatchOffer offer, LaneCandidate candidate, LaneEnv env, long remaining) {
        if (!(candidate.adapter() instanceof LinearVirtualCraftingAdapter adapter)) {
            return 0;
        }
        boolean unbounded = adapter instanceof UnboundedVirtualCraftingAdapter;
        long maximum = unbounded ? remaining
                : Math.min(remaining, virtualPushLimiter.remaining(candidate.lane(), offer.tick()));
        if (maximum <= 0 || !offer.canAfford(1)) {
            return 0;
        }
        var result = adapter.planVirtualWithBinding(
                env.level(), env.pos(), offer.pattern(),
                BatchCopies.copy(offer.template()), candidate.handle(), source
        );
        if (result == null || result.outputs().isEmpty()) {
            return 0;
        }

        maximum = Math.min(maximum, BatchCopies.maxScalableCopies(result.outputs()));
        long copies = BatchCopies.fittingLong(maximum, offer::canAfford);
        if (copies <= 0) {
            return 0;
        }
        var products = BatchCopies.scale(result.outputs(), copies);
        var soundId = adapter.flushSoundId();
        if (!unbounded && !virtualPushLimiter.tryAcquire(candidate.lane(), offer.tick(), (int) copies)) {
            return 0;
        }
        outputs.enqueueVirtual(products, adapter, env, candidate.handle(), soundId);
        return copies;
    }

    private int acceptPhysicalBatch(BatchOffer offer, LaneCandidate candidate, LaneEnv env, long remaining) {
        var lane = candidate.lane();
        long tick = offer.tick();
        if (!(candidate.adapter() instanceof InputBatchCraftingAdapter adapter) || !cooldownTable.isReady(lane, tick)) {
            return 0;
        }
        if (!adapter.canDispatch(env.level(), env.pos(), candidate.handle())) {
            cooldownTable.recordFailure(lane, tick);
            return 0;
        }
        if (host.getReturnMode() == ReturnMode.AUTO) {
            provider.collectBeforeBatch(adapter, env);
        }

        var plan = adapter.planWithBinding(
                env.level(), env.pos(), offer.pattern(),
                BatchCopies.copy(offer.template()), candidate.handle(), source, host
        );
        var ports = PendingBatchInputs.prepare(plan, adapter);
        int maximum = (int) Math.min(remaining, inputBatchLimiter.remaining(lane, tick));
        int copies = ports.isEmpty() ? 0 : BatchCopies.fitting(maximum, n -> fitsPorts(offer, ports, n));
        if (copies <= 0) {
            cooldownTable.recordFailure(lane, tick);
            return 0;
        }
        if (!inputBatchLimiter.tryAcquire(lane, tick, copies)) {
            return 0;
        }

        pendingInputs.adopt(PendingBatchInputs.scale(ports, copies));
        cooldownTable.recordSuccess(lane);
        return copies;
    }

    private boolean fitsPorts(BatchOffer offer, List<PendingBatchInputs.Delivery> ports, int copies) {
        if (!offer.canAfford(copies)) {
            return false;
        }
        try {
            for (var delivery : PendingBatchInputs.scale(ports, copies)) {
                if (insertBatchDelivery(offer.level(), delivery, Actionable.SIMULATE) != delivery.stack().amount()) {
                    return false;
                }
            }
            return true;
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    private long insertBatchDelivery(ServerLevel providerLevel, PendingBatchInputs.Delivery delivery, Actionable mode) {
        var dimension = ResourceKey.create(Registries.DIMENSION, delivery.dimension());
        var target = providerLevel.getServer().getLevel(dimension);
        if (target == null || !target.isLoaded(delivery.pos())) {
            return 0;
        }
        var block = target.getBlockState(delivery.pos()).getBlock();
        if (!delivery.block().equals(BuiltInRegistries.BLOCK.getKey(block))) {
            return 0;
        }
        if (delivery.adapter().equals(AdapterIds.RESONANT)) {
            return mode == Actionable.MODULATE ? ResonantDispatch.insert(target, delivery, source) : 0;
        }
        for (var candidate : MultiblockAdapterRegistry.activeAdapters()) {
            if (candidate instanceof InputBatchCraftingAdapter adapter
                    && adapter.batchAdapterId().equals(delivery.adapter())) {
                return adapter.insertBatchInput(
                        target, delivery.pos(), delivery.face(),
                        delivery.stack(), mode, source
                );
            }
        }
        return 0;
    }

    void deliverPendingInputs(ServerLevel level) {
        try {
            pendingInputs.deliver(delivery -> insertBatchDelivery(level, delivery, Actionable.MODULATE));
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Delivery stopped with pending inputs: %s", failure);
        } finally {
            host.saveChanges();
        }
    }

    /**
     * Tries to admit a single virtual craft into the batch accumulator.
     * One push acquires at most one lane: AE views the push as a single
     * completed craft, regardless of how many candidates exist.
     */
    boolean tryVirtualPush(
            ServerLevel level,
            IPatternDetails pattern,
            KeyCounter[] inputs,
            PatternBinding binding,
            long gameTick
    ) {
        for (var candidate : binding.candidates()) {
            if (candidate.mode() != BindingMode.VIRTUAL) {
                continue;
            }
            boolean unbounded = candidate.adapter() instanceof UnboundedVirtualCraftingAdapter;
            if (!unbounded && !virtualPushLimiter.hasCapacity(candidate.lane(), gameTick)) {
                continue;
            }

            var env = lanes.resolve(level, candidate);
            if (env == null) {
                continue;
            }

            if (!(candidate.adapter() instanceof VirtualCraftingAdapter virtualAdapter)) {
                continue;
            }

            var result = virtualAdapter.planVirtualWithBinding(
                    env.level(), env.pos(), pattern, inputs, candidate.handle(), source);
            if (result == null || result.outputs().isEmpty()) {
                continue;
            }

            var soundId = virtualAdapter.flushSoundId();
            if (!unbounded && !virtualPushLimiter.tryAcquire(candidate.lane(), gameTick)) {
                continue;
            }
            outputs.enqueueSingle(result.outputs(), virtualAdapter, env, candidate.handle(), soundId);
            return true;
        }
        return false;
    }
}
