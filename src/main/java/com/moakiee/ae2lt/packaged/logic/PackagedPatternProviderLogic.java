package com.moakiee.ae2lt.packaged.logic;

import com.moakiee.ae2lt.packaged.logic.multiblock.LinearVirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.UnboundedVirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.ProviderInternalCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.InputBatchCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.AdaptiveReturnSchedule;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BatchCopies;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.TickFailureSet;
import com.moakiee.ae2lt.packaged.logic.multiblock.mekmm.MekanismMoreMachinesAdapter;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;

import appeng.api.config.Actionable;
import appeng.api.config.LockCraftingMode;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IManagedGridNode;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.item.MultiblockAdapterItem;
import com.moakiee.ae2lt.packaged.item.AdapterIds;
import com.moakiee.ae2lt.packaged.item.ResonantPackagedCoreItem;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantDispatch;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantLayout;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantPatternAccess;
import com.moakiee.ae2lt.packaged.mixin.PatternProviderLogicAccessor;
import com.moakiee.ae2lt.packaged.logic.multiblock.AdapterPersistentScope;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchExecutor;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapterRegistry;
import com.moakiee.ae2lt.packaged.logic.multiblock.NeighborMainBlockIndex;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft.AnvilCraftAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCooldownTable;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneRateLimiter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBindingTable;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingOutputBuffer;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.patternprovider.PatternProviderPowerCost;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ProviderMode;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ReturnMode;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderLogic;

/**
 * Packaged pattern provider scheduling.
 *
 * <p>Compared to the stable provider foundation this class
 * implements:
 * <ul>
 *   <li><b>Bind once on first use.</b> Recipe / structure search runs in
 *       {@link MultiblockAdapter#bind} and caches an opaque handle inside
 *       {@link PatternBindingTable}. Subsequent pushes skip directly to layout.</li>
 *   <li><b>Virtual batch accumulation.</b> Virtual adapters (no in-world delay)
 *       deposit outputs into {@link PendingOutputBuffer}; the buffer
 *       flushes every {@value PendingOutputBuffer#FLUSH_INTERVAL_TICKS} ticks.
 *       Workbench lanes follow the CPU copy budget; other virtual lanes use
 *       a {@link LaneRateLimiter} capped at 64 pushes per tick.</li>
 *   <li><b>Real dispatch.</b> Per push: optionally return outputs, then run
 *       {@link MultiblockAdapter#canDispatch} &rarr; {@code planWithBinding}.
 *       Failures route the lane through {@link LaneCooldownTable}'s retry
 *       schedule; MekMM instead retries failed requests on the next tick.</li>
 *   <li><b>Auto-return.</b> MekMM polls independently at 1–20 tick intervals;
 *       other real lanes retain the 20-tick sweep and pre-dispatch collection.
 *       Virtual lanes never store outputs in the world.</li>
 * </ul>
 */
public class PackagedPatternProviderLogic extends StablePatternProviderLogic
        implements com.moakiee.thunderbolt.api.crafting.batch.IBatchCraftingProvider {

    /** Maximum virtual-craft acquisitions per lane per game tick. */
    private static final int VIRTUAL_PUSH_CAP_PER_LANE_PER_TICK = 64;
    private static final String TAG_PENDING_OUTPUTS = "ae2ltpp_pending_outputs";

    /** Discovery interval, also used for non-MekMM output polling. */
    private static final int AUTO_RETURN_INTERVAL_TICKS = 20;

    private final NeighborMainBlockIndex neighborIndex;
    private final PatternBindingTable bindingTable = new PatternBindingTable();
    private WeakReference<Collection<?>> bindingRecipeSnapshot = new WeakReference<>(null);
    private final Map<IPatternDetails, java.util.Optional<ResonantPatternAccess.Data>> resonantPatterns = new java.util.IdentityHashMap<>();
    private final LaneCooldownTable cooldownTable = new LaneCooldownTable();
    private record MekTarget(ResourceLocation dimension, BlockPos controller) {}
    private record MekRequest(MekTarget target, IPatternDetails pattern, Object mode) {}
    private final TickFailureSet<MekRequest> mekFailures = new TickFailureSet<>();
    private final AdaptiveReturnSchedule<MekTarget> mekReturns = new AdaptiveReturnSchedule<>();
    private final Map<MekTarget, MultiblockAdapter> mekReturnTargets = new HashMap<>();
    private final LaneRateLimiter virtualPushLimiter =
            new LaneRateLimiter(VIRTUAL_PUSH_CAP_PER_LANE_PER_TICK);
    private final PendingOutputBuffer pendingOutputs = new PendingOutputBuffer();
    private final PendingBatchInputs pendingBatchInputs = new PendingBatchInputs();
    private final LaneRateLimiter inputBatchLimiter = new LaneRateLimiter(BatchCopies.MAX_PER_LANE);
    private static final String TAG_BATCH_INPUTS = "ae2ltpp_batch_inputs";
    private static final String TAG_LEGACY_VIRTUAL_OUTPUTS = "ae2ltpp_virtual_outputs";

    /** Round-robin cursor across real candidates within a single binding. */
    private int realPushRoundRobin;

    /** Last regular discovery tick; MIN_VALUE forces first run. */
    private long lastAutoReturnTick = Long.MIN_VALUE;

    /**
     * Sound id captured from the most recent virtual push, replayed by
     * {@link #playFlushSound} when the batch surfaces. Last-write-wins across
     * heterogeneous adapter mixes (rare in practice — providers usually only
     * border one machine kind), and cleared on each flush so an idle window
     * never spuriously replays a stale cue.
     */
    @Nullable
    private ResourceLocation pendingFlushSoundId;

    @Nullable
    private PendingVirtualFlushEffect pendingFlushEffect;

    public PackagedPatternProviderLogic(IManagedGridNode mainNode,
                                        PackagedPatternProviderBlockEntity host) {
        super(mainNode, host);
        this.neighborIndex = new NeighborMainBlockIndex(host.getBlockPos());
    }

    public record MachineRecognition(int count, Component names) {
        public static final MachineRecognition EMPTY = new MachineRecognition(0, Component.empty());
    }

    /** Read-only machine discovery for the open menu, independent of recipe binding and dispatch. */
    public MachineRecognition getMachineRecognition() {
        if (!(getProviderHost().getLevel() instanceof ServerLevel level)) return MachineRecognition.EMPTY;
        var machines = new java.util.LinkedHashMap<GlobalPos, Component>();
        var core = installedAdapterStack();
        if (core.getItem() instanceof ResonantPackagedCoreItem) {
            var layout = ResonantPackagedCoreItem.layout(core);
            if (layout != null) {
                for (var anchor : resonantAnchors(level, layout, level.getGameTime())) {
                    machines.put(GlobalPos.of(anchor.level().dimension(), anchor.pos()),
                            anchor.level().getBlockState(anchor.pos()).getBlock().getName());
                }
            }
        } else if (getProviderHost().getProviderMode() == ProviderMode.NORMAL) {
            for (var face : Direction.values()) {
                addRecognizedMachine(machines, level, getProviderHost().getBlockPos().relative(face));
            }
        } else {
            for (var connection : getValidConnections(level, level.getGameTime())) {
                var targetLevel = level.getServer().getLevel(connection.dimension());
                if (targetLevel != null) addRecognizedMachine(machines, targetLevel, connection.pos());
            }
        }
        if (machines.isEmpty()) return MachineRecognition.EMPTY;
        var names = Component.empty();
        for (var name : machines.values()) {
            if (!names.getSiblings().isEmpty()) names.append(", ");
            names.append(name);
        }
        return new MachineRecognition(machines.size(), names);
    }

    private static void addRecognizedMachine(Map<GlobalPos, Component> machines, ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos)) return;
        var adapter = MultiblockAdapterRegistry.find(level, pos, level.getBlockEntity(pos));
        if (adapter == null) return;
        if (adapter instanceof MekanismMoreMachinesAdapter) {
            pos = MekanismMoreMachinesAdapter.resolveMainPos(level, pos);
            if (!level.isLoaded(pos)) return;
        }
        machines.put(GlobalPos.of(level.dimension(), pos.immutable()), level.getBlockState(pos).getBlock().getName());
    }

    // ===== Pattern lifecycle =====

    @Override
    public void updatePatterns() {
        super.updatePatterns();
        bindingTable.invalidateAll();
        resonantPatterns.clear();
        resetMekScheduling();
    }

    @Override
    public void onNeighborChanged() {
        neighborIndex.invalidate();
        bindingTable.invalidateAll();
        resetMekScheduling();
        cooldownTable.clear();
        super.onNeighborChanged();
    }

    @Override
    public void onHostStateChanged() {
        bindingTable.invalidateAll();
        resetMekScheduling();
        pruneStaleLaneState();
        super.onHostStateChanged();
    }

    /**
     * Wipes every cached binding so the next push re-runs {@code bind()}.
     * The binding path detects the server RecipeManager's immutable recipe-map replacement,
     * including script reloads that do not send a client RecipesUpdatedEvent.
     */
    public void onRecipesReloaded() {
        bindingTable.invalidateAll();
        resetMekScheduling();
    }

    /**
     * Hook called by the BlockEntity when the packaged core slot is edited.
     * The set of unlock-able adapter ids may have changed, so every cached
     * binding (which encodes the per-candidate "is this core sufficient?"
     * decision implicitly) needs to be recomputed on next push.
     */
    public void onAdapterSlotChanged() {
        bindingTable.invalidateAll();
        resetMekScheduling();
        cooldownTable.clear();
        super.onHostStateChanged();
    }

    /**
     * Provider-owned persistent flag store handed to multiblock adapters.
     *
     * <p>The host {@link PackagedPatternProviderBlockEntity} implements
     * {@link AdapterPersistentScope} directly; this helper just narrows the
     * cast in one place so the rest of the logic can hand the scope around
     * without each call site repeating the type cast (and so a future host
     * variant that doesn't implement the interface still type-checks here,
     * falling back to {@link AdapterPersistentScope#NOOP}).
     */
    private AdapterPersistentScope adapterScope() {
        if (getProviderHost() instanceof AdapterPersistentScope scope) {
            return scope;
        }
        return AdapterPersistentScope.NOOP;
    }

    @Override
    public boolean isBusy() {
        return pendingBatchInputs.hasPending() || super.isBusy();
    }

    private boolean batchControlsAllowDispatch() {
        // Preserve pulse, lock-until-result and blocking semantics through the existing single path.
        return !isBlocking() && getConfigManager().getSetting(appeng.api.config.Settings.LOCK_CRAFTING_MODE)
                == LockCraftingMode.NONE;
    }

    private void resetMekScheduling() {
        mekFailures.clear();
        mekReturns.clear();
        mekReturnTargets.clear();
        lastAutoReturnTick = Long.MIN_VALUE;
    }

    private MekTarget mekTarget(LaneEnv env) {
        return new MekTarget(env.level().dimension().location(),
                MekanismMoreMachinesAdapter.resolveMainPos(env.level(), env.pos()).immutable());
    }

    private boolean dispatchReady(LaneCandidate candidate, IPatternDetails pattern, LaneEnv env, long tick) {
        if (candidate.adapter() instanceof MekanismMoreMachinesAdapter mek) {
            return env != null && mekFailures.isReady(new MekRequest(mekTarget(env), pattern,
                    mek.dispatchMode(env.level(), env.pos())), tick);
        }
        return cooldownTable.isReady(candidate.lane(), tick);
    }

    private void dispatchFailed(LaneCandidate candidate, IPatternDetails pattern, LaneEnv env, long tick) {
        if (candidate.adapter() instanceof MekanismMoreMachinesAdapter mek) {
            if (env != null) mekFailures.recordFailure(new MekRequest(mekTarget(env), pattern,
                    mek.dispatchMode(env.level(), env.pos())), tick);
        } else cooldownTable.recordFailure(candidate.lane(), tick);
    }

    private void dispatchSucceeded(LaneCandidate candidate, LaneEnv env, long tick) {
        cooldownTable.recordSuccess(candidate.lane());
        if (candidate.adapter() instanceof MekanismMoreMachinesAdapter
                && getProviderHost().getReturnMode() == ReturnMode.AUTO) {
            var target = mekTarget(env);
            mekReturnTargets.put(target, candidate.adapter());
            mekReturns.wake(target, tick);
            alertGridTick();
        }
    }

    @Override
    public long getBatchCapacity(IPatternDetails details) {
        if (!getGridNode().isActive() || isBusy() || getCraftingLockedReason() != LockCraftingMode.NONE) return 0;
        if (installedAdapterStack().getItem() instanceof ResonantPackagedCoreItem) {
            return ResonantPackagedCoreItem.layout(installedAdapterStack()) != null
                    && getAvailablePatterns().contains(details) && resonantPattern(details) != null ? 1 : 0;
        }
        if (PackagedCoreBootstrap.isCorePattern(details) || !BatchCopies.eligible(details) || !batchControlsAllowDispatch()) return 1;
        if (!getAvailablePatterns().contains(details)
                || !(getProviderHost().getLevel() instanceof ServerLevel level)) return 0;
        long tick = level.getGameTime();
        var binding = getOrComputeBinding(level, details, tick);
        long capacity = 0;
        boolean ordinary = false;
        for (var candidate : binding.candidates()) {
            if (candidate.mode() == BindingMode.VIRTUAL && candidate.adapter() instanceof LinearVirtualCraftingAdapter) {
                if (candidate.adapter() instanceof UnboundedVirtualCraftingAdapter) return Long.MAX_VALUE;
                capacity += virtualPushLimiter.remaining(candidate.lane(), tick);
            } else if (candidate.mode() == BindingMode.REAL && candidate.adapter() instanceof InputBatchCraftingAdapter) {
                var env = resolveLaneEnv(level, candidate);
                if (env != null && dispatchReady(candidate, details, env, tick)) {
                    if (candidate.adapter().canDispatch(env.level(), env.pos(), candidate.handle())) {
                        capacity += inputBatchLimiter.remaining(candidate.lane(), tick);
                    } else dispatchFailed(candidate, details, env, tick);
                }
            } else ordinary = true;
        }
        return Math.max(capacity, ordinary ? 1 : 0);
    }

    PackagedPatternProviderBlockEntity packagedHost() {
        return (PackagedPatternProviderBlockEntity) getProviderHost();
    }

    @Override
    public long pushBatch(IPatternDetails pattern, KeyCounter[] oneCopyTemplate, long maxCraft) {
        if (maxCraft <= 0) return 0;
        if (PackagedCoreBootstrap.isCorePattern(pattern) || installedAdapterStack().getItem() instanceof ResonantPackagedCoreItem) {
            return oneCopyTemplate != null && pushPattern(pattern, BatchCopies.copy(oneCopyTemplate))
                    ? maxCraft - 1 : maxCraft;
        }
        if (oneCopyTemplate == null || !BatchCopies.eligible(pattern) || !batchControlsAllowDispatch()
                || !getGridNode().isActive() || isBusy() || getCraftingLockedReason() != LockCraftingMode.NONE
                || !getAvailablePatterns().contains(pattern)
                || !(getProviderHost().getLevel() instanceof ServerLevel level)) return maxCraft;
        long tick = level.getGameTime();
        var binding = getOrComputeBinding(level, pattern, tick);
        // Stateful virtual operations must charge and roll each copy independently.
        if (binding.candidates().stream().anyMatch(c -> c.adapter() instanceof AnvilCraftAdapter)) {
            return pushPattern(pattern, BatchCopies.copy(oneCopyTemplate)) ? maxCraft - 1 : maxCraft;
        }
        var grid = getGridNode().getGrid();
        double oneCopyCost = PatternProviderPowerCost.totalCost(oneCopyTemplate);
        if (!Double.isFinite(oneCopyCost) || oneCopyCost < 0) return maxCraft;
        long remaining = maxCraft;
        try {
            for (var candidate : binding.candidates()) {
                if (remaining <= 0 || pendingBatchInputs.hasPending()) break;
                var env = resolveLaneEnv(level, candidate);
                if (env == null) continue;
                long accepted = 0;
                if (candidate.mode() == BindingMode.VIRTUAL
                        && candidate.adapter() instanceof LinearVirtualCraftingAdapter adapter) {
                    boolean unbounded = adapter instanceof UnboundedVirtualCraftingAdapter;
                    long maximum = unbounded ? remaining
                            : Math.min(remaining, virtualPushLimiter.remaining(candidate.lane(), tick));
                    if (maximum <= 0 || !PatternProviderPowerCost.canAfford(grid, oneCopyCost)) continue;
                    // Only adapters explicitly promising pure, linear evaluation enter this path.
                    var result = adapter.planVirtualWithBinding(env.level(), env.pos(), pattern,
                            BatchCopies.copy(oneCopyTemplate), candidate.handle(), getActionSource());
                    if (result == null || result.outputs().isEmpty()) continue;
                    maximum = Math.min(maximum, BatchCopies.maxScalableCopies(result.outputs()));
                    long copies = BatchCopies.fittingLong(maximum,
                            n -> PatternProviderPowerCost.canAfford(grid, oneCopyCost * n));
                    if (copies <= 0) continue;
                    List<GenericStack> outputs;
                    try { outputs = BatchCopies.scale(result.outputs(), copies); }
                    catch (ArithmeticException | IllegalArgumentException overflow) { continue; }
                    var soundId = adapter.flushSoundId();
                    if (!unbounded && !virtualPushLimiter.tryAcquire(candidate.lane(), tick, (int) copies)) continue;
                    pendingOutputs.enqueue(outputs);
                    remaining -= copies;
                    pendingFlushSoundId = soundId;
                    pendingFlushEffect = new PendingVirtualFlushEffect(adapter, env.level(), env.pos(), candidate.handle());
                    accepted = copies;
                } else if (candidate.mode() == BindingMode.REAL
                        && candidate.adapter() instanceof InputBatchCraftingAdapter adapter) {
                    if (!dispatchReady(candidate, pattern, env, tick)) continue;
                    if (!adapter.canDispatch(env.level(), env.pos(), candidate.handle())) {
                        dispatchFailed(candidate, pattern, env, tick);
                        continue;
                    }
                    if (!(adapter instanceof MekanismMoreMachinesAdapter)
                            && getProviderHost().getReturnMode() == ReturnMode.AUTO) {
                        insertOutputsToReturnInv(adapter.extractOutputs(env.level(), env.pos(),
                                getOrBuildOutputFilter(), getActionSource(), adapterScope()));
                    }
                    var plan = adapter.planWithBinding(env.level(), env.pos(), pattern,
                            BatchCopies.copy(oneCopyTemplate), candidate.handle(), getActionSource(), adapterScope());
                    var ports = PendingBatchInputs.prepare(plan, adapter);
                    if (ports.isEmpty()) {
                        dispatchFailed(candidate, pattern, env, tick);
                        continue;
                    }
                    int maximum = (int) Math.min(remaining, inputBatchLimiter.remaining(candidate.lane(), tick));
                    int copies;
                    if (adapter.hasExactBatchInputReceipts()) {
                        int affordable = PatternProviderPowerCost.affordableCopies(grid, oneCopyCost, maximum);
                        copies = PendingBatchInputs.fittingByReceipt(ports, affordable,
                                delivery -> adapter.batchInputAmountLimit(delivery.stack()),
                                delivery -> insertBatchDelivery(level, delivery, Actionable.SIMULATE));
                    } else {
                        // Preserve probe order for integrations without exact partial-receipt semantics.
                        copies = BatchCopies.fitting(maximum, n -> {
                            if (!PatternProviderPowerCost.canAfford(grid, oneCopyCost * n)) return false;
                            try {
                                for (var port : ports) {
                                    var delivery = port.withAmount(Math.multiplyExact(port.stack().amount(), n));
                                    if (insertBatchDelivery(level, delivery, Actionable.SIMULATE) < delivery.stack().amount()) return false;
                                }
                                return true;
                            } catch (ArithmeticException overflow) { return false; }
                        });
                    }
                    if (copies <= 0) {
                        dispatchFailed(candidate, pattern, env, tick);
                        continue;
                    }
                    if (!inputBatchLimiter.tryAcquire(candidate.lane(), tick, copies)) continue;
                    // Ownership transfers for the entire accepted batch. A MODULATE race cannot return
                    // a partial template to the CPU: persist every unfinished port and retry it instead.
                    pendingBatchInputs.adopt(PendingBatchInputs.scale(ports, copies));
                    remaining -= copies;
                    dispatchSucceeded(candidate, env, tick);
                    accepted = copies;
                }
                if (accepted > 0) {
                    PatternProviderPowerCost.consumeRaw(grid, oneCopyCost * accepted);
                    recordSuccessfulPush(pattern);
                    getProviderHost().saveChanges();
                    alertGridTick();
                    if (pendingBatchInputs.hasPending()) {
                        try {
                            pendingBatchInputs.deliver(delivery -> insertBatchDelivery(level, delivery, Actionable.MODULATE));
                        } finally { getProviderHost().saveChanges(); }
                    }
                }
            }
        } catch (RuntimeException | LinkageError failure) {
            // Thunderbolt refunds the entire call if pushBatch throws. Once outputs or physical
            // inputs are owned here, only the not-yet-accepted copies may go back to the CPU.
            appeng.core.AELog.warn("[ae2ltpp] Batch dispatch stopped after accepting %d copies: %s",
                    maxCraft - remaining, failure);
        }
        return remaining;
    }

    private long insertBatchDelivery(ServerLevel providerLevel, PendingBatchInputs.Delivery delivery, Actionable mode) {
        var targetLevel = providerLevel.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, delivery.dimension()));
        if (targetLevel == null || !targetLevel.isLoaded(delivery.pos())
                || !BuiltInRegistries.BLOCK.getKey(targetLevel.getBlockState(delivery.pos()).getBlock()).equals(delivery.block())) return 0;
        if (delivery.adapter().equals(AdapterIds.RESONANT)) {
            // Routed inputs are already accepted and paid for. Keep their original destination after core changes.
            return mode == Actionable.MODULATE ? ResonantDispatch.insert(targetLevel, delivery, getActionSource()) : 0;
        }
        var adapter = MultiblockAdapterRegistry.inputBatchAdapter(delivery.adapter());
        return adapter == null ? 0 : adapter.insertBatchInput(targetLevel, delivery.pos(), delivery.face(),
                delivery.stack(), mode, getActionSource());
    }

    @Override
    public void writeToNBT(CompoundTag tag, HolderLookup.Provider registries) {
        super.writeToNBT(tag, registries);
        tag.put(TAG_BATCH_INPUTS, pendingBatchInputs.writeToNBT(registries));
        tag.put(TAG_PENDING_OUTPUTS, pendingOutputs.writeToNBT(registries));
        // A reused tag must not retain an older copy of the same output queue.
        tag.remove(TAG_LEGACY_VIRTUAL_OUTPUTS);
    }

    @Override
    public void readFromNBT(CompoundTag tag, HolderLookup.Provider registries) {
        super.readFromNBT(tag, registries);
        pendingBatchInputs.readFromNBT(tag.getList(TAG_BATCH_INPUTS, Tag.TAG_COMPOUND), registries);
        String outputsTag = tag.contains(TAG_PENDING_OUTPUTS, Tag.TAG_LIST)
                ? TAG_PENDING_OUTPUTS : TAG_LEGACY_VIRTUAL_OUTPUTS;
        pendingOutputs.readFromNBT(tag.getList(outputsTag, Tag.TAG_COMPOUND), registries);
        virtualPushLimiter.clear();
        inputBatchLimiter.clear();
        resetMekScheduling();
        pendingFlushEffect = null;
        pendingFlushSoundId = null;
    }

    @Override
    public void addDrops(List<ItemStack> drops) {
        flushBeforeDrops();
        super.addDrops(drops);
        var host = getProviderHost();
        for (var stack : pendingOutputs.snapshot()) {
            stack.what().addDrops(stack.amount(), drops, host.getLevel(), host.getBlockPos());
        }
        for (var delivery : pendingBatchInputs.snapshot()) {
            delivery.stack().what().addDrops(delivery.stack().amount(), drops, host.getLevel(), host.getBlockPos());
        }
    }

    /** Return owned resources while the provider still has its grid, before non-item drop hooks run. */
    private void flushBeforeDrops() {
        var grid = getGridNode().getGrid();
        if (grid == null) return;
        var storage = grid.getStorageService().getInventory();
        var source = getActionSource();
        try {
            getInternalReturnInv().injectIntoNetwork(storage, source, stack -> {});
            pendingOutputs.deliver(stack -> storage.insert(stack.what(), stack.amount(), Actionable.MODULATE, source));
            pendingBatchInputs.deliver(delivery -> storage.insert(delivery.stack().what(),
                    delivery.stack().amount(), Actionable.MODULATE, source));
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Removal flush stopped; dropping known remainders where supported: %s", failure);
        } finally {
            getProviderHost().saveChanges();
        }
    }

    @Override
    public void clearContent() {
        super.clearContent();
        pendingOutputs.clear();
        pendingBatchInputs.clear();
        virtualPushLimiter.clear();
        inputBatchLimiter.clear();
        resetMekScheduling();
        pendingFlushEffect = null;
        pendingFlushSoundId = null;
    }

    // ===== Push path =====

    @Override
    public boolean pushPattern(IPatternDetails patternDetails, KeyCounter[] inputHolder) {
        if (pendingBatchInputs.hasPending()) return false;
        if (!getGridNode().isActive()) {
            return false;
        }
        if (!getAvailablePatterns().contains(patternDetails)) {
            return false;
        }
        if (getCraftingLockedReason() != LockCraftingMode.NONE) {
            return false;
        }

        var level = getProviderHost().getLevel();
        if (!(level instanceof ServerLevel sl)) {
            return false;
        }

        double cost = PatternProviderPowerCost.totalCost(inputHolder);
        var grid = getGridNode().getGrid();
        if (!PatternProviderPowerCost.canAfford(grid, cost)) {
            return false;
        }

        // Recheck the live installed core only when the craft can actually complete.
        // It stays available throughout planning and prerequisite crafts, and never enters CPU inputs.
        if (getProviderHost() instanceof com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity packaged
                && PackagedCoreBootstrap.isCorePattern(patternDetails)) {
            for (var holder : sl.getRecipeManager().getAllRecipesFor(com.moakiee.ae2lt.packaged.recipe.CoreUpgradeRecipes.TYPE.get())) {
                var recipe = holder.value();
                int mode = recipe.completionMode(installedAdapterStack(), patternDetails, inputHolder);
                if (mode < 0) continue;
                // A local installation order owns the real output receipt. Never fake a terminal's item delivery.
                if (mode == 0 && !packaged.getCoreOrder().awaitsInstallation(AEItemKey.of(recipe.result()))) continue;
                if (mode == 0) packaged.getAdapterInv().setItemDirect(0, ItemStack.EMPTY);
                enqueuePendingOutputs(List.of(new GenericStack(AEItemKey.of(recipe.result()), 1)));
                PatternProviderPowerCost.consumeRaw(grid, cost);
                recordSuccessfulPush(patternDetails);
                return true;
            }
        }
        long gameTick = sl.getGameTime();
        if (installedAdapterStack().getItem() instanceof ResonantPackagedCoreItem) {
            var layout = ResonantPackagedCoreItem.layout(installedAdapterStack());
            return layout != null && tryResonantPush(sl, layout, patternDetails, inputHolder, cost, gameTick);
        }
        var binding = getOrComputeBinding(sl, patternDetails, gameTick);
        if (!binding.isMatched()) {
            return false;
        }

        if (tryVirtualPush(sl, patternDetails, inputHolder, binding, gameTick)) {
            PatternProviderPowerCost.consumeRaw(grid, cost);
            recordSuccessfulPush(patternDetails);
            return true;
        }

        if (tryRealDispatch(sl, patternDetails, inputHolder, binding, gameTick)) {
            PatternProviderPowerCost.consumeRaw(grid, cost);
            recordSuccessfulPush(patternDetails);
            return true;
        }

        return false;
    }

    private List<ResonantDispatch.Anchor> resonantAnchors(ServerLevel level, ResonantLayout layout, long tick) {
        var anchors = new ArrayList<ResonantDispatch.Anchor>();
        if (getProviderHost().getProviderMode() == ProviderMode.NORMAL) {
            for (var face : getProviderHost().getTargets()) {
                var anchor = new ResonantDispatch.Anchor(level, getProviderHost().getBlockPos().relative(face), face.getOpposite());
                if (ResonantDispatch.validAnchor(layout, anchor)) anchors.add(anchor);
            }
        } else {
            for (var connection : getValidConnections(level, tick)) {
                var targetLevel = level.getServer().getLevel(connection.dimension());
                if (targetLevel == null) continue;
                var anchor = new ResonantDispatch.Anchor(targetLevel, connection.pos(), connection.boundFace());
                if (ResonantDispatch.validAnchor(layout, anchor)) anchors.add(anchor);
            }
        }
        return anchors;
    }

    private boolean tryResonantPush(ServerLevel level, ResonantLayout layout, IPatternDetails pattern,
                                    KeyCounter[] inputs, double cost, long tick) {
        var data = resonantPattern(pattern);
        if (data == null) return false;
        var anchors = resonantAnchors(level, layout, tick);
        for (int i = 0; i < anchors.size(); i++) {
            int index = Math.floorMod(realPushRoundRobin + i, anchors.size());
            var anchor = anchors.get(index);
            var deliveries = ResonantDispatch.plan(layout, data, inputs, anchor, getProviderHost().getBlockPos());
            if (deliveries == null) continue;
            try {
                if (!ResonantDispatch.canInsertAll(anchor.level(), deliveries, getActionSource(), isBlocking(),
                        ((PatternProviderLogicAccessor) this).ae2ltpp$getPatternInputs())) continue;
            } catch (RuntimeException | LinkageError failure) {
                appeng.core.AELog.warn("[ae2ltpp] Resonant target simulation failed: %s", failure);
                continue;
            }
            // Acquire the complete craft before any native insertion. A partial receipt can never refund the CPU.
            pendingBatchInputs.adopt(deliveries);
            realPushRoundRobin = (index + 1) % anchors.size();
            try {
                getProviderHost().saveChanges();
                PatternProviderPowerCost.consumeRaw(getGridNode().getGrid(), cost);
                recordSuccessfulPush(pattern);
                pendingBatchInputs.deliver(delivery -> insertBatchDelivery(level, delivery, Actionable.MODULATE));
            } catch (RuntimeException | LinkageError failure) {
                appeng.core.AELog.warn("[ae2ltpp] Resonant craft accepted; preserving undelivered inputs: %s", failure);
            } finally {
                getProviderHost().saveChanges();
                alertGridTick();
            }
            return true;
        }
        return false;
    }

    @Nullable
    private ResonantPatternAccess.Data resonantPattern(IPatternDetails pattern) {
        return resonantPatterns.computeIfAbsent(pattern, p -> java.util.Optional.ofNullable(ResonantPatternAccess.read(p)))
                .orElse(null);
    }

    /**
     * Tries to admit a single virtual craft into the batch accumulator.
     * One push acquires at most one lane: AE views the push as a single
     * completed craft, regardless of how many candidates exist.
     */
    private boolean tryVirtualPush(ServerLevel level, IPatternDetails pattern, KeyCounter[] inputs,
                                   PatternBinding binding, long gameTick) {
        for (var candidate : binding.candidates()) {
            if (candidate.mode() != BindingMode.VIRTUAL) {
                continue;
            }
            boolean unbounded = candidate.adapter() instanceof UnboundedVirtualCraftingAdapter;
            if (!unbounded && !virtualPushLimiter.hasCapacity(candidate.lane(), gameTick)) {
                continue;
            }

            var env = resolveLaneEnv(level, candidate);
            if (env == null) {
                continue;
            }

            if (!(candidate.adapter() instanceof VirtualCraftingAdapter virtualAdapter)) {
                continue;
            }

            var result = virtualAdapter.planVirtualWithBinding(
                    env.level(), env.pos(), pattern, inputs, candidate.handle(), getActionSource());
            if (result == null || result.outputs().isEmpty()) {
                continue;
            }

            if (!unbounded && !virtualPushLimiter.tryAcquire(candidate.lane(), gameTick)) {
                continue;
            }
            if (!result.commit().apply(stack -> enqueuePendingOutputs(List.of(stack)))) continue;
            enqueuePendingOutputs(result.outputs());
            // Remember the adapter's flush cue for the next batch surface;
            // last-write-wins is fine because providers typically border one
            // machine kind and players hear at most one cue per 10t window.
            var sid = virtualAdapter.flushSoundId();
            if (sid != null) {
                pendingFlushSoundId = sid;
            }
            pendingFlushEffect = new PendingVirtualFlushEffect(
                    virtualAdapter, env.level(), env.pos(), candidate.handle());
            return true;
        }
        return false;
    }

    /**
     * Tries to dispatch one real candidate using the three-step flow:
     * optionally extract, gate on {@code canDispatch}, then plan + execute.
     */
    private boolean tryRealDispatch(ServerLevel level, IPatternDetails pattern, KeyCounter[] inputs,
                                    PatternBinding binding, long gameTick) {
        var realCandidates = new ArrayList<LaneCandidate>();
        for (var c : binding.candidates()) {
            if (c.mode() == BindingMode.REAL) {
                realCandidates.add(c);
            }
        }
        if (realCandidates.isEmpty()) {
            return false;
        }

        int total = realCandidates.size();
        var filter = getOrBuildOutputFilter();
        for (int i = 0; i < total; i++) {
            int idx = Math.floorMod(realPushRoundRobin + i, total);
            var candidate = realCandidates.get(idx);

            var env = resolveLaneEnv(level, candidate);
            if (!dispatchReady(candidate, pattern, env, gameTick)) continue;
            if (env == null) {
                dispatchFailed(candidate, pattern, env, gameTick);
                continue;
            }

            // OFF means the provider must not pull completed products from the
            // machine. Previously this pre-dispatch cleanup ran unconditionally,
            // which made auto-return effectively active even while its GUI button
            // showed OFF.
            if (!(candidate.adapter() instanceof MekanismMoreMachinesAdapter)
                    && getProviderHost().getReturnMode() == ReturnMode.AUTO) {
                var extracted = candidate.adapter().extractOutputs(
                        env.level(), env.pos(), filter, getActionSource(), adapterScope());
                if (!extracted.isEmpty()) {
                    insertOutputsToReturnInv(extracted);
                }
            }

            // 1. Cheap gate: is the machine accepting?
            if (!candidate.adapter().canDispatch(env.level(), env.pos(), candidate.handle())) {
                dispatchFailed(candidate, pattern, env, gameTick);
                continue;
            }

            if (isBlocking() && candidate.adapter() instanceof MekanismMoreMachinesAdapter mek
                    && mek.containsPatternInput(env.level(), env.pos(),
                            ((com.moakiee.ae2lt.packaged.mixin.PatternProviderLogicAccessor) this).ae2ltpp$getPatternInputs())) {
                dispatchFailed(candidate, pattern, env, gameTick);
                continue;
            }

            // 2. Build and execute the plan
            var plan = candidate.adapter().planWithBinding(
                    env.level(), env.pos(), pattern, inputs, candidate.handle(),
                    getActionSource(), adapterScope());
            boolean success;
            if (candidate.adapter() instanceof MekanismMoreMachinesAdapter mek) {
                success = dispatchMekInputs(level, plan, mek);
            } else {
                success = plan != null && DispatchExecutor.execute(plan, getActionSource(), this::enqueuePendingOutputs).success();
            }
            if (!success) {
                dispatchFailed(candidate, pattern, env, gameTick);
                continue;
            }

            dispatchSucceeded(candidate, env, gameTick);
            realPushRoundRobin = (idx + 1) % total;
            return true;
        }
        return false;
    }

    private boolean dispatchMekInputs(ServerLevel level,
                                      com.moakiee.ae2lt.packaged.logic.multiblock.DispatchPlan plan,
                                      MekanismMoreMachinesAdapter adapter) {
        var ports = PendingBatchInputs.prepare(plan, adapter);
        if (ports.isEmpty()) return false;
        for (var delivery : ports) {
            if (insertBatchDelivery(level, delivery, Actionable.SIMULATE) < delivery.stack().amount()) return false;
        }
        // Once accepted, keep the exact unfinished ports, just like AE2's send list.
        pendingBatchInputs.adopt(ports);
        getProviderHost().saveChanges();
        alertGridTick();
        try {
            pendingBatchInputs.deliver(delivery -> insertBatchDelivery(level, delivery, Actionable.MODULATE));
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Accepted MekMM input delivery interrupted: %s", failure.toString());
        } finally {
            getProviderHost().saveChanges();
        }
        return true;
    }

    // ===== Tick =====

    /**
     * Tell the grid ticker we still have work whenever any virtual product is
     * waiting in the batch. Otherwise the ticker can put us to SLEEP between
     * pushes and the trailing partial batch (the last craft of an order, e.g.
     * the final 4 of a 12-product order on a 9x9 EC table) would never flush
     * &mdash; users see "短 4 个" no matter how large the order is.
     */
    @Override
    public boolean hasAnyTickWork() {
        return super.hasAnyTickWork() || pendingOutputs.hasPending() || pendingBatchInputs.hasPending();
    }

    @Override
    protected boolean canDelayTick() {
        if (pendingOutputs.hasPending() || pendingBatchInputs.hasPending() || !getInternalReturnInv().isEmpty()
                || getProviderHost().getReturnMode() != ReturnMode.AUTO
                || !(getProviderHost().getLevel() instanceof ServerLevel level)
                || lastAutoReturnTick == Long.MIN_VALUE) return false;
        long tick = level.getGameTime();
        long elapsed = tick - lastAutoReturnTick;
        // IDLE is exactly GRID_TICK_MAX in AE2. If interrupted early, stay urgent until the next
        // regular poll instead of overshooting a deadline. Pushes and state changes already alert the grid.
        return elapsed >= 0 && elapsed <= AUTO_RETURN_INTERVAL_TICKS - GRID_TICK_MAX
                && mekReturns.nextPollTick() - tick >= GRID_TICK_MAX;
    }

    @Override
    public void tickAutoReturn() {
        if (!hasAnyTickWork()) {
            return;
        }

        var level = getProviderHost().getLevel();
        if (!(level instanceof ServerLevel sl)) {
            return;
        }
        long gameTick = sl.getGameTime();

        if (pendingBatchInputs.hasPending() && getGridNode().isActive()) {
            try {
                pendingBatchInputs.deliver(delivery -> insertBatchDelivery(sl, delivery, Actionable.MODULATE));
            } catch (RuntimeException | LinkageError failure) {
                appeng.core.AELog.warn("[ae2ltpp] Pending input delivery stopped; retaining known remainders: %s", failure);
            } finally {
                getProviderHost().saveChanges();
            }
        }

        // Each receipt is deducted separately; a blocked return inventory keeps
        // its exact undelivered balance in the persistent queue.
        if (pendingOutputs.tickFlush(gameTick, this::deliverOutput)) {
            getProviderHost().saveChanges();
            runPendingFlushEffect();
            playFlushSound(sl);
        }

        if (getProviderHost().getReturnMode() != ReturnMode.AUTO || !getGridNode().isActive()) {
            return;
        }

        boolean regularDue = lastAutoReturnTick == Long.MIN_VALUE
                || gameTick - lastAutoReturnTick >= AUTO_RETURN_INTERVAL_TICKS;
        if (installedAdapterStack().getItem() instanceof ResonantPackagedCoreItem) {
            var layout = ResonantPackagedCoreItem.layout(installedAdapterStack());
            if (regularDue && !pendingBatchInputs.hasPending()) {
                if (layout != null) {
                    for (var anchor : resonantAnchors(sl, layout, gameTick)) {
                        try {
                            ResonantDispatch.extractOutputs(layout, anchor, getProviderHost().getBlockPos(),
                                    getOrBuildOutputFilter(), getActionSource(), stack -> enqueuePendingOutputs(List.of(stack)));
                        } catch (RuntimeException | LinkageError failure) {
                            appeng.core.AELog.warn("[ae2ltpp] Resonant output collection stopped: %s", failure);
                        }
                    }
                }
                lastAutoReturnTick = gameTick;
            }
            return;
        }
        if (regularDue || mekReturns.hasDue(gameTick)) {
            runAutoReturnTick(sl, gameTick, regularDue);
            if (regularDue) lastAutoReturnTick = gameTick;
        }
    }

    private void runAutoReturnTick(ServerLevel level, long gameTick, boolean regularDue) {
        var filter = getOrBuildOutputFilter();
        if (filter.isEmpty()) {
            mekReturns.clear();
            mekReturnTargets.clear();
            return;
        }
        if (!regularDue) {
            // Fast polls reuse discovered controllers instead of searching every wireless adapter.
            for (var entry : mekReturnTargets.entrySet()) {
                var target = entry.getKey();
                if (!mekReturns.isDue(target, gameTick)) continue;
                var targetLevel = level.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, target.dimension()));
                if (targetLevel == null || !targetLevel.isLoaded(target.controller())) {
                    mekReturns.record(target, gameTick, false);
                    continue;
                }
                collectMekOutputs(entry.getValue(), targetLevel, target, filter, gameTick);
            }
            return;
        }
        var seen = new HashSet<MekTarget>();
        if (getProviderHost().getProviderMode() == ProviderMode.NORMAL) {
            autoReturnNormal(level, filter, gameTick, regularDue, seen);
        } else {
            autoReturnWireless(level, filter, gameTick, regularDue, seen);
        }
        mekReturns.retainAll(seen);
        mekReturnTargets.keySet().retainAll(seen);
    }

    private void autoReturnNormal(ServerLevel level, AllowedOutputFilter filter,
                                  long gameTick, boolean regularDue, Set<MekTarget> seen) {
        for (var face : neighborIndex.adapterFaces(level)) {
            var adapter = neighborIndex.getAdapter(face);
            if (adapter == null || adapter instanceof VirtualCraftingAdapter) {
                continue;
            }
            var pos = getProviderHost().getBlockPos().relative(face);
            pollOutputs(adapter, level, pos, filter, gameTick, regularDue, seen);
        }
    }

    private void autoReturnWireless(ServerLevel providerLevel,
                                     AllowedOutputFilter filter,
                                     long gameTick, boolean regularDue, Set<MekTarget> seen) {
        var valid = getValidConnections(providerLevel, gameTick);
        if (valid.isEmpty()) {
            return;
        }
        var server = providerLevel.getServer();
        for (var conn : valid) {
            var targetLevel = server.getLevel(conn.dimension());
            if (targetLevel == null || !targetLevel.isLoaded(conn.pos())) {
                continue;
            }
            // BE may be null for block-only targets; pass through to find
            // regardless so each adapter can decide whether it applies.
            var be = targetLevel.getBlockEntity(conn.pos());
            var adapter = MultiblockAdapterRegistry.find(targetLevel, conn.pos(), be);
            if (adapter == null || adapter instanceof VirtualCraftingAdapter) {
                continue;
            }
            pollOutputs(adapter, targetLevel, conn.pos(), filter, gameTick, regularDue, seen);
        }
    }

    private void pollOutputs(MultiblockAdapter adapter, ServerLevel level, BlockPos pos,
                             AllowedOutputFilter filter, long tick, boolean regularDue, Set<MekTarget> seen) {
        if (adapter instanceof MekanismMoreMachinesAdapter) {
            var target = mekTarget(new LaneEnv(level, pos));
            mekReturnTargets.put(target, adapter);
            if (!seen.add(target) || !mekReturns.isDue(target, tick)) return;
            collectMekOutputs(adapter, level, target, filter, tick);
            return;
        }
        if (!regularDue) return;
        var outputs = adapter.extractOutputs(level, pos, filter, getActionSource(), adapterScope());
        if (!outputs.isEmpty()) insertOutputsToReturnInv(outputs);
    }

    private void collectMekOutputs(MultiblockAdapter adapter, ServerLevel level, MekTarget target,
                                   AllowedOutputFilter filter, long tick) {
        var outputs = adapter.extractOutputs(level, target.controller(), filter, getActionSource(), adapterScope());
        mekReturns.record(target, tick, !outputs.isEmpty());
        if (!outputs.isEmpty()) insertOutputsToReturnInv(outputs);
    }

    // ===== Binding =====

    private PatternBinding getOrComputeBinding(ServerLevel level, IPatternDetails pattern, long gameTick) {
        // RecipeManager.getRecipes() is the cached values view of its immutable by-name map.
        // Vanilla reload and replaceRecipes publish a new view; unchanged pushes cost one identity check.
        var recipes = level.getRecipeManager().getRecipes();
        if (bindingRecipeSnapshot.get() != recipes) {
            onRecipesReloaded();
            // An idle provider must not keep an entire obsolete recipe map alive after a reload.
            bindingRecipeSnapshot = new WeakReference<>(recipes);
        }
        var existing = bindingTable.getFresh(pattern, gameTick);
        if (existing != null) {
            return existing;
        }
        var fresh = computeBinding(level, pattern, gameTick);
        bindingTable.put(pattern, fresh);
        return fresh;
    }

    private PatternBinding computeBinding(ServerLevel level, IPatternDetails pattern, long gameTick) {
        var candidates = new ArrayList<LaneCandidate>();
        var mode = getProviderHost().getProviderMode();
        var installedCard = installedAdapterStack();

        for (var adapter : MultiblockAdapterRegistry.activeAdapters()) {
            if (!(adapter instanceof ProviderInternalCraftingAdapter internal)
                    || !isAdapterUnlocked(adapter, level, getProviderHost().getBlockPos(), installedCard)) continue;
            var result = adapter.bind(level, getProviderHost().getBlockPos(), pattern);
            if (result != null && result.mode() == BindingMode.VIRTUAL) {
                candidates.add(new LaneCandidate(new LaneKey.InternalLane(internal.internalLaneId()),
                        adapter, result.handle(), result.mode()));
                // One internal lane for the combined core, even when multiple mods offer this conversion.
                break;
            }
        }

        if (mode == ProviderMode.NORMAL) {
            for (var face : neighborIndex.adapterFaces(level)) {
                var adapter = neighborIndex.getAdapter(face);
                if (adapter == null) {
                    continue;
                }
                var pos = getProviderHost().getBlockPos().relative(face);
                adapter = adapter.forCore(level, pos, installedCard);
                if (!isAdapterUnlocked(adapter, level, pos, installedCard)
                        && !PackagedCoreBootstrap.allows(pattern, adapter.requiredAdapterId(level, pos))) {
                    continue;
                }
                var result = adapter.bind(level, pos, pattern);
                if (result != null) {
                    candidates.add(new LaneCandidate(
                            new LaneKey.FaceLane(face), adapter, result.handle(), result.mode()));
                }
            }
        } else {
            var server = level.getServer();
            for (var conn : getValidConnections(level, gameTick)) {
                var targetLevel = server.getLevel(conn.dimension());
                if (targetLevel == null || !targetLevel.isLoaded(conn.pos())) {
                    continue;
                }
                // BE may be null for non-tile blocks; each adapter's
                // recognizesMain must filter for itself.
                var be = targetLevel.getBlockEntity(conn.pos());
                var adapter = MultiblockAdapterRegistry.find(targetLevel, conn.pos(), be);
                if (adapter == null) {
                    continue;
                }
                adapter = adapter.forCore(targetLevel, conn.pos(), installedCard);
                if (!isAdapterUnlocked(adapter, targetLevel, conn.pos(), installedCard)
                        && !PackagedCoreBootstrap.allows(pattern, adapter.requiredAdapterId(targetLevel, conn.pos()))) {
                    continue;
                }
                var result = adapter.bind(targetLevel, conn.pos(), pattern);
                if (result != null) {
                    candidates.add(new LaneCandidate(
                            new LaneKey.ConnLane(conn), adapter, result.handle(), result.mode()));
                }
            }
        }

        return candidates.isEmpty()
                ? PatternBinding.unmatched(gameTick)
                : new PatternBinding(candidates, gameTick);
    }

    /**
     * Resolves a {@link LaneCandidate} to its live world position and verifies the
     * adapter still recognizes the block there. Returns {@code null} when the
     * binding is stale (block changed / chunk unloaded / wireless target gone).
     */
    @Nullable
    private LaneEnv resolveLaneEnv(ServerLevel providerLevel, LaneCandidate candidate) {
        var lane = candidate.lane();
        if (lane instanceof LaneKey.InternalLane internalLane) {
            if (!(candidate.adapter() instanceof ProviderInternalCraftingAdapter internal)
                    || !internal.internalLaneId().equals(internalLane.adapterId())
                    || !isAdapterUnlocked(candidate.adapter(), providerLevel,
                            getProviderHost().getBlockPos(), installedAdapterStack())) return null;
            return new LaneEnv(providerLevel, getProviderHost().getBlockPos());
        }
        if (lane instanceof LaneKey.FaceLane(Direction face)) {
            var pos = getProviderHost().getBlockPos().relative(face);
            if (!providerLevel.isLoaded(pos)) {
                return null;
            }
            // BE may be null for plain blocks. Defer the "is this still my
            // multiblock?" check to recognizesMain, which each adapter
            // implements with the right BE / BlockState mix.
            var be = providerLevel.getBlockEntity(pos);
            if (!candidate.adapter().recognizesMain(providerLevel, pos, be)) {
                return null;
            }
            return new LaneEnv(providerLevel, pos);
        }
        if (lane instanceof LaneKey.ConnLane connLane) {
            var conn = connLane.connection();
            var targetLevel = providerLevel.getServer().getLevel(conn.dimension());
            if (targetLevel == null || !targetLevel.isLoaded(conn.pos())) {
                return null;
            }
            var be = targetLevel.getBlockEntity(conn.pos());
            if (!candidate.adapter().recognizesMain(targetLevel, conn.pos(), be)) {
                return null;
            }
            return new LaneEnv(targetLevel, conn.pos());
        }
        return null;
    }

    private void pruneStaleLaneState() {
        Set<LaneKey> active = new HashSet<>();
        for (var adapter : MultiblockAdapterRegistry.activeAdapters()) {
            if (adapter instanceof ProviderInternalCraftingAdapter internal) {
                active.add(new LaneKey.InternalLane(internal.internalLaneId()));
            }
        }
        for (var dir : EnumSet.allOf(Direction.class)) {
            active.add(new LaneKey.FaceLane(dir));
        }
        for (var conn : getProviderHost().getConnections()) {
            active.add(new LaneKey.ConnLane(conn));
        }
        cooldownTable.retainAll(active);
        virtualPushLimiter.retainAll(active);
        inputBatchLimiter.retainAll(active);
    }

    // ===== Output delivery =====

    /**
     * Inserts packaged-provider outputs without silently swallowing products.
     *
     * <p>AE2LT's machine auto-return now uses transactional output sinks, but
     * virtual crafts produce their outputs directly inside this addon's batch
     * accumulator. If the grid cannot currently pay for or accept those outputs,
     * they must remain queued here because there is no remote machine to re-poll.
     *
     * <p>This method queues the full extraction before delivering whatever the
     * grid can pay for. Leftovers stay in {@link #pendingOutputs} so the next flush (or
     * the next time energy is available) can finish delivering it.
     */
    private void insertOutputsToReturnInv(List<GenericStack> outputs) {
        if (outputs.isEmpty()) return;
        // Take ownership of the entire extraction before attempting delivery.
        // A full return inventory or a later failed delivery cannot lose the tail.
        enqueuePendingOutputs(outputs);
        try {
            pendingOutputs.deliver(this::deliverOutput);
            runPendingFlushEffect();
            if (getProviderHost().getLevel() instanceof ServerLevel level) playFlushSound(level);
        } finally {
            getProviderHost().saveChanges();
        }
    }

    private long deliverOutput(GenericStack stack) {
        var grid = getGridNode().getGrid();
        long affordable = PatternProviderPowerCost.maxAffordable(grid, stack.what(), stack.amount());
        if (affordable <= 0) return 0;
        long inserted = getInternalReturnInv().insert(0, stack.what(), affordable, Actionable.MODULATE);
        if (inserted > 0) PatternProviderPowerCost.consume(grid, stack.what(), inserted);
        return inserted;
    }

    private void enqueuePendingOutputs(List<GenericStack> outputs) {
        if (outputs.isEmpty()) return;
        pendingOutputs.enqueue(outputs);
        try {
            getProviderHost().saveChanges();
            alertGridTick();
        } catch (RuntimeException | LinkageError failure) {
            // Ownership is already in the persistent buffer; throwing would let the CPU refund again.
            appeng.core.AELog.warn("[ae2ltpp] Pending outputs retained, but host notification failed: %s", failure);
        }
    }

    /**
     * Optional "products arrived" cue, played at the provider after a virtual
     * batch surfaces. Only fires when the contributing adapter explicitly
     * supplies a signature sound id via
     * {@link VirtualCraftingAdapter#flushSoundId()}; adapters that don't
     * (e.g. plain crafting tables) stay silent — the player already hears
     * their AE terminal click on receipt, so a generic chime would be noise.
     *
     * <p>Volume / pitch are tuned low so cluster setups (many providers
     * flushing in the same tick) don't roar.
     */
    private void playFlushSound(ServerLevel level) {
        var sound = resolveFlushSoundEvent();
        // Consume the cached id either way so a stale id from one batch can't
        // bleed into the next; the next push will set a fresh one.
        pendingFlushSoundId = null;
        if (sound == null) {
            return;
        }
        var pos = getProviderHost().getBlockPos();
        level.playSound(null, pos,
                sound,
                SoundSource.BLOCKS,
                0.5f, 1.0f);
    }

    /**
     * Looks up the most recently cached sound id in the live registry.
     * Returns {@code null} when there's no cached id, or when the id resolves
     * to nothing (mod absent / sound renamed) — callers fall back to the
     * generic cue in that case.
     */
    @Nullable
    private SoundEvent resolveFlushSoundEvent() {
        var id = pendingFlushSoundId;
        if (id == null) {
            return null;
        }
        return BuiltInRegistries.SOUND_EVENT.get(id);
    }

    private void runPendingFlushEffect() {
        var effect = pendingFlushEffect;
        pendingFlushEffect = null;
        if (effect == null) {
            return;
        }
        effect.adapter().onVirtualBatchFlush(
                effect.level(), effect.pos(), effect.handle(), getActionSource());
    }

    // ===== Packaged core gating =====

    /**
     * @return the packaged-core ItemStack currently installed in the provider's
     * adapter slot, or {@link ItemStack#EMPTY} when the slot is empty.
     */
    private ItemStack installedAdapterStack() {
        if (getProviderHost() instanceof PackagedPatternProviderBlockEntity packaged) {
            return packaged.getInstalledAdapterStack();
        }
        return ItemStack.EMPTY;
    }

    /**
     * Decides whether the adapter at {@code pos} is allowed to participate in
     * binding given the currently-installed packaged core. Adapters whose
     * {@code requiredAdapterId} returns null are always allowed; otherwise the
     * installed core must {@link MultiblockAdapterItem#covers} the required id
     * (this handles EC's tier-cover-down chain transparently).
     */
    private static boolean isAdapterUnlocked(MultiblockAdapter adapter,
                                              ServerLevel level,
                                              BlockPos pos,
                                              ItemStack installedCard) {
        var required = adapter.requiredAdapterId(level, pos);
        if (required == null) {
            return true;
        }
        return MultiblockAdapterItem.stackCovers(installedCard, required);
    }

    // ===== Helpers =====

    private record LaneEnv(ServerLevel level, BlockPos pos) {}

    private record PendingVirtualFlushEffect(VirtualCraftingAdapter adapter,
                                             ServerLevel level,
                                             BlockPos pos,
                                             Object handle) {
    }

}
