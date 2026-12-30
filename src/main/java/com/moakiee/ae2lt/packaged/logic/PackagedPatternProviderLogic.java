package com.moakiee.ae2lt.packaged.logic;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToLongFunction;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

import appeng.api.config.Actionable;
import appeng.api.config.LockCraftingMode;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.IManagedGridNode;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;

import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.multiblock.AdapterPersistentScope;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapterRegistry;
import com.moakiee.ae2lt.packaged.logic.multiblock.NeighborMainBlockIndex;
import com.moakiee.ae2lt.packaged.logic.multiblock.ProviderInternalCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BatchCopies;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBindingTable;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs.Delivery;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingOutputBuffer;
import com.moakiee.ae2lt.packaged.mixin.PatternProviderLogicAccessor;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.patternprovider.InsertOnlyPatternProviderReturnInventory;
import com.moakiee.ae2lt.packaged.patternprovider.PatternProviderPowerCost;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ProviderMode;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ReturnMode;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.WirelessConnection;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderLogic;

/**
 * Owns the AE2 lifecycle, bindings, receipts and persistent queues. The core and lane modules
 * decide where and how to dispatch. A successful batch transfers ownership before accounting;
 * only the unaccepted suffix may be returned to the CPU.
 */
public class PackagedPatternProviderLogic extends StablePatternProviderLogic
        implements com.moakiee.thunderbolt.api.crafting.batch.IBatchCraftingProvider {

    private static final String TAG_PENDING_OUTPUTS = "ae2ltpp_pending_outputs";

    private static final int AUTO_RETURN_INTERVAL_TICKS = 20;

    private final NeighborMainBlockIndex neighborIndex;
    private final DeliveryTracker<GenericStack> outputDelivery = new DeliveryTracker<>(this::deliverOutput);
    private final PatternBindingTable bindingTable = new PatternBindingTable();
    private WeakReference<Collection<?>> bindingRecipeSnapshot = new WeakReference<>(null);
    private final PendingOutputBuffer pendingOutputs = new PendingOutputBuffer();
    private final PendingBatchInputs pendingBatchInputs = new PendingBatchInputs();
    private static final String TAG_BATCH_INPUTS = "ae2ltpp_batch_inputs";
    private static final String TAG_LEGACY_VIRTUAL_OUTPUTS = "ae2ltpp_virtual_outputs";

    private final DispatchAccess access = new DispatchAccess();
    private final PackagedCoreDispatch cores = new PackagedCoreDispatch(access);
    private final VirtualLaneDispatch virtualLanes = new VirtualLaneDispatch(access);
    private final PhysicalLaneDispatch physicalLanes;

    /** Last regular discovery tick; MIN_VALUE forces first run. */
    private long lastAutoReturnTick = Long.MIN_VALUE;

    public PackagedPatternProviderLogic(IManagedGridNode mainNode,
                                        PackagedPatternProviderBlockEntity host) {
        super(mainNode, host);
        this.neighborIndex = new NeighborMainBlockIndex(host.getBlockPos());
        this.physicalLanes = new PhysicalLaneDispatch(access, neighborIndex);
    }

    public record MachineRecognition(int count, Component names) {
        public static final MachineRecognition EMPTY = new MachineRecognition(0, Component.empty());
    }

    /** Read-only machine discovery for the open menu, independent of recipe binding and dispatch. */
    public MachineRecognition getMachineRecognition() {
        if (!(getProviderHost().getLevel() instanceof ServerLevel level)) return MachineRecognition.EMPTY;
        var machines = new java.util.LinkedHashMap<GlobalPos, Component>();
        var core = installedAdapterStack();
        if (cores.exclusive(core)) {
            cores.recognize(level, core, machines);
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
        pos = PhysicalLaneDispatch.machinePosition(adapter, level, pos);
        if (!level.isLoaded(pos)) return;
        machines.put(GlobalPos.of(level.dimension(), pos.immutable()), level.getBlockState(pos).getBlock().getName());
    }

    // ===== Pattern lifecycle =====

    @Override
    public void updatePatterns() {
        super.updatePatterns();
        bindingTable.invalidateAll();
        cores.invalidatePatterns();
        resetScheduling();
    }

    @Override
    public void onNeighborChanged() {
        neighborIndex.invalidate();
        bindingTable.invalidateAll();
        resetScheduling();
        physicalLanes.clearCooldowns();
        super.onNeighborChanged();
    }

    @Override
    public void onHostStateChanged() {
        bindingTable.invalidateAll();
        resetScheduling();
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
        resetScheduling();
    }

    /**
     * Hook called by the BlockEntity when the packaged core slot is edited.
     * The set of unlock-able adapter ids may have changed, so every cached
     * binding (which encodes the per-candidate "is this core sufficient?"
     * decision implicitly) needs to be recomputed on next push.
     */
    public void onAdapterSlotChanged() {
        bindingTable.invalidateAll();
        resetScheduling();
        physicalLanes.clearCooldowns();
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

    private void resetScheduling() {
        physicalLanes.resetScheduling();
        lastAutoReturnTick = Long.MIN_VALUE;
    }

    @Override
    public long getBatchCapacity(IPatternDetails details) {
        if (!getGridNode().isActive() || isBusy() || getCraftingLockedReason() != LockCraftingMode.NONE) return 0;
        var core = installedAdapterStack();
        if (cores.exclusive(core)) {
            return getAvailablePatterns().contains(details) && cores.accepts(core, details) ? 1 : 0;
        }
        if (PackagedCoreDispatch.isCorePattern(details) || !BatchCopies.eligible(details) || !batchControlsAllowDispatch()) return 1;
        if (!getAvailablePatterns().contains(details)
                || !(getProviderHost().getLevel() instanceof ServerLevel level)) return 0;
        long tick = level.getGameTime();
        var binding = getOrComputeBinding(level, details, tick);
        long capacity = 0;
        boolean ordinary = false;
        for (var candidate : binding.candidates()) {
            long available = candidate.mode() == BindingMode.VIRTUAL
                    ? virtualLanes.capacity(candidate, tick)
                    : physicalLanes.capacity(level, candidate, details, tick);
            if (available == Long.MAX_VALUE) return Long.MAX_VALUE;
            if (available < 0) ordinary = true;
            else capacity += available;
        }
        return Math.max(capacity, ordinary ? 1 : 0);
    }

    PackagedPatternProviderBlockEntity packagedHost() {
        return (PackagedPatternProviderBlockEntity) getProviderHost();
    }

    @Override
    public long pushBatch(IPatternDetails pattern, KeyCounter[] oneCopyTemplate, long maxCraft) {
        if (maxCraft <= 0) return 0;
        if (PackagedCoreDispatch.isCorePattern(pattern) || cores.exclusive(installedAdapterStack())) {
            return oneCopyTemplate != null && pushPattern(pattern, BatchCopies.copy(oneCopyTemplate))
                    ? maxCraft - 1 : maxCraft;
        }
        if (oneCopyTemplate == null || !BatchCopies.eligible(pattern) || !batchControlsAllowDispatch()
                || !getGridNode().isActive() || isBusy() || getCraftingLockedReason() != LockCraftingMode.NONE
                || !getAvailablePatterns().contains(pattern)
                || !(getProviderHost().getLevel() instanceof ServerLevel level)) return maxCraft;
        long tick = level.getGameTime();
        var binding = getOrComputeBinding(level, pattern, tick);
        var grid = getGridNode().getGrid();
        double oneCopyCost = PatternProviderPowerCost.totalCost(oneCopyTemplate);
        if (!Double.isFinite(oneCopyCost) || oneCopyCost < 0) return maxCraft;
        long remaining = maxCraft;
        try {
            for (var candidate : binding.candidates()) {
                if (remaining <= 0 || pendingBatchInputs.hasPending()) break;
                var env = resolveLaneEnv(level, candidate);
                if (env == null) continue;
                boolean virtual = candidate.mode() == BindingMode.VIRTUAL;
                long accepted = virtual
                        ? virtualLanes.acceptBatch(candidate, env, pattern, oneCopyTemplate, remaining, tick, grid, oneCopyCost)
                        : physicalLanes.acceptBatch(level, candidate, env, pattern, oneCopyTemplate, remaining, tick, grid, oneCopyCost);
                if (accepted <= 0) continue;
                remaining -= accepted;
                accountForAcceptedPush(pattern, grid, oneCopyCost * accepted);
                getProviderHost().saveChanges();
                alertGridTick();
                if (pendingBatchInputs.hasPending()) {
                    try {
                        pendingBatchInputs.deliver(delivery -> insertBatchDelivery(level, delivery, Actionable.MODULATE));
                    } finally { getProviderHost().saveChanges(); }
                }
            }
        } catch (RuntimeException | LinkageError failure) {
            // Thunderbolt refunds the entire call if pushBatch throws. Once outputs or physical
            // inputs are owned here, only the not-yet-accepted copies may go back to the CPU.
            if (remaining < maxCraft) notifyOwnedResources();
            appeng.core.AELog.warn("[ae2ltpp] Batch dispatch stopped after accepting %d copies: %s",
                    maxCraft - remaining, failure);
        }
        return remaining;
    }

    private long insertBatchDelivery(ServerLevel providerLevel, PendingBatchInputs.Delivery delivery, Actionable mode) {
        var targetLevel = providerLevel.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, delivery.dimension()));
        if (targetLevel == null || !targetLevel.isLoaded(delivery.pos())
                || !BuiltInRegistries.BLOCK.getKey(targetLevel.getBlockState(delivery.pos()).getBlock()).equals(delivery.block())) return 0;
        if (PackagedCoreDispatch.owns(delivery)) {
            return PackagedCoreDispatch.insert(targetLevel, delivery, mode, getActionSource());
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
        clearDispatchState();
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
        clearDispatchState();
    }

    private void clearDispatchState() {
        virtualLanes.clear();
        physicalLanes.clearLimiter();
        resetScheduling();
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

        if (!cores.tryUpgrade(sl, patternDetails, inputHolder)) {
            long tick = sl.getGameTime();
            var core = installedAdapterStack();
            if (cores.exclusive(core)) {
                if (!cores.tryRoute(sl, core, patternDetails, inputHolder, tick)) return false;
            } else {
                var binding = getOrComputeBinding(sl, patternDetails, tick);
                if (!binding.isMatched()) return false;
                if (!virtualLanes.trySingle(sl, patternDetails, inputHolder, binding, tick)
                        && !physicalLanes.trySingle(sl, patternDetails, inputHolder, binding, tick)) return false;
            }
        }

        // All modules have now accepted this craft. A notification or delivery failure cannot
        // undo that receipt. Grouped ports and routed cores both use the saved destinations.
        boolean routed = pendingBatchInputs.hasPending();
        try {
            if (routed) markOwnedResourcesDirty();
            accountForAcceptedPush(patternDetails, grid, cost);
            if (routed) pendingBatchInputs.deliver(delivery -> insertBatchDelivery(sl, delivery, Actionable.MODULATE));
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Craft accepted; preserving known remainders: %s", failure);
        } finally {
            if (routed) notifyOwnedResources();
        }
        return true;
    }

    private void accountForAcceptedPush(IPatternDetails pattern, IGrid grid, double cost) {
        try {
            PatternProviderPowerCost.consumeRaw(grid, cost);
        } finally {
            recordSuccessfulPush(pattern);
        }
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
                && physicalLanes.nextPollTick() - tick >= GRID_TICK_MAX;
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

        if (pendingBatchInputs.hasPending() && getGridNode().isActive()
                && retryInputs(pendingBatchInputs, delivery -> insertBatchDelivery(sl, delivery, Actionable.MODULATE))) {
            getProviderHost().saveChanges();
        }

        flushPendingOutputs(gameTick, false);

        if (getProviderHost().getReturnMode() != ReturnMode.AUTO || !getGridNode().isActive()) {
            return;
        }

        boolean regularDue = lastAutoReturnTick == Long.MIN_VALUE
                || gameTick - lastAutoReturnTick >= AUTO_RETURN_INTERVAL_TICKS;
        var core = installedAdapterStack();
        boolean exclusive = cores.exclusive(core);
        if (exclusive && (!regularDue || pendingBatchInputs.hasPending())) return;
        if (!regularDue && physicalLanes.nextPollTick() > gameTick) return;
        // A synchronous neighbor change during extraction must leave discovery due again.
        if (regularDue) lastAutoReturnTick = gameTick;
        try {
            if (exclusive) cores.collectOutputs(sl, core, gameTick);
            else physicalLanes.collectOutputs(sl, gameTick, regularDue);
        } catch (RuntimeException | LinkageError failure) {
            if (regularDue) lastAutoReturnTick = Long.MIN_VALUE;
            throw failure;
        }
    }

    /** A blocked port is polled every tick. Persist only a change of input ownership. */
    static boolean retryInputs(PendingBatchInputs inputs, ToLongFunction<PendingBatchInputs.Delivery> sink) {
        var delivery = new DeliveryTracker<>(sink);
        try {
            inputs.deliver(delivery);
            return delivery.receipts != 0;
        } catch (RuntimeException | LinkageError failure) {
            // An uncertain receipt removes that port from automatic retry, even on the first input.
            appeng.core.AELog.warn("[ae2ltpp] Pending input delivery stopped; retaining known remainders: %s", failure);
            return true;
        }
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
                    || !PackagedCoreDispatch.canBind(adapter, level, getProviderHost().getBlockPos(), installedCard, null)) continue;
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
                if (!PackagedCoreDispatch.canBind(adapter, level, pos, installedCard, pattern)) {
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
                if (!PackagedCoreDispatch.canBind(adapter, targetLevel, conn.pos(), installedCard, pattern)) {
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
                    || !PackagedCoreDispatch.canBind(candidate.adapter(), providerLevel,
                            getProviderHost().getBlockPos(), installedAdapterStack(), null)) return null;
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
        physicalLanes.retainAll(active);
        virtualLanes.retainAll(active);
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
        flushPendingOutputs(0, true);
    }

    private void flushPendingOutputs(long gameTick, boolean immediate) {
        long before = outputDelivery.receipts;
        try {
            if (immediate) pendingOutputs.deliver(outputDelivery);
            else pendingOutputs.tickFlush(gameTick, outputDelivery);
        } finally {
            // An earlier key may have been accepted before a later delivery failed.
            if (outputDelivery.receipts != before) {
                try {
                    getProviderHost().saveChanges();
                } catch (RuntimeException | LinkageError failure) {
                    appeng.core.AELog.warn("[ae2ltpp] Cannot mark delivered outputs dirty: %s", failure);
                }
            }
        }
        // A due flush can be fully rejected. Keep the arrival cue for the first receipt.
        if (outputDelivery.receipts == before) return;
        virtualLanes.onReceipt();
    }

    private long deliverOutput(GenericStack stack) {
        // Resolve at delivery time so a host overriding getInternalReturnInv()
        // retains the same inventory for queued, external and removal paths.
        var paidReturns = new InsertOnlyPatternProviderReturnInventory(getInternalReturnInv(), this);
        return paidReturns.insert(0, stack.what(), stack.amount(), Actionable.MODULATE);
    }

    /** Count receipts, not units: pending totals can span multiple long-sized chunks. */
    private static final class DeliveryTracker<T> implements ToLongFunction<T> {
        private final ToLongFunction<T> sink;
        private long receipts;

        DeliveryTracker(ToLongFunction<T> sink) {
            this.sink = sink;
        }

        @Override
        public long applyAsLong(T value) {
            long accepted = sink.applyAsLong(value);
            if (accepted > 0) receipts++;
            return accepted;
        }
    }

    private void enqueuePendingOutputs(List<GenericStack> outputs) {
        if (outputs.isEmpty()) return;
        pendingOutputs.enqueue(outputs);
        notifyOwnedResources();
    }

    private void markOwnedResourcesDirty() {
        try {
            getProviderHost().saveChanges();
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Cannot mark owned resources dirty: %s", failure);
        }
    }

    private void notifyOwnedResources() {
        markOwnedResourcesDirty();
        try {
            alertGridTick();
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Resources retained, but host notification failed: %s", failure);
        }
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

    record LaneEnv(ServerLevel level, BlockPos pos) {}

    /** Live host operations for provider-local modules. No world or grid snapshot survives a call. */
    final class DispatchAccess {
        // Shared by all physical destinations, including a routed core.
        int cursor;

        PackagedPatternProviderBlockEntity host() { return packagedHost(); }
        IActionSource source() { return getActionSource(); }
        AllowedOutputFilter outputFilter() { return getOrBuildOutputFilter(); }
        AdapterPersistentScope scope() { return adapterScope(); }
        boolean blocking() { return isBlocking(); }

        Set<AEKey> patternInputs() {
            return ((PatternProviderLogicAccessor) PackagedPatternProviderLogic.this).ae2ltpp$getPatternInputs();
        }

        List<WirelessConnection> connections(ServerLevel level, long tick) {
            return getValidConnections(level, tick);
        }

        @Nullable LaneEnv resolve(ServerLevel level, LaneCandidate candidate) {
            return resolveLaneEnv(level, candidate);
        }

        void collect(List<GenericStack> outputs) { insertOutputsToReturnInv(outputs); }
        void enqueue(List<GenericStack> outputs) { enqueuePendingOutputs(outputs); }

        // Batch ownership must be recorded before any power, host or delivery callback.
        void buffer(List<GenericStack> outputs) { pendingOutputs.enqueue(outputs); }
        void adopt(List<Delivery> inputs) { pendingBatchInputs.adopt(inputs); }

        long insert(ServerLevel level, Delivery port, Actionable mode) {
            return insertBatchDelivery(level, port, mode);
        }
    }
}
