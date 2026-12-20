package com.moakiee.ae2lt.packaged.logic;

import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

import appeng.api.config.LockCraftingMode;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.networking.IManagedGridNode;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;

import com.moakiee.ae2lt.api.compat.ValueIO;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.item.ResonantPackagedCoreItem;
import com.moakiee.ae2lt.packaged.logic.ProviderLanes.LaneEnv;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchExecutor;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BatchCopies;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCooldownTable;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneRateLimiter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBindingTable;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingOutputBuffer;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantDispatch;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantLayout;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantPatternAccess;
import com.moakiee.ae2lt.packaged.mixin.PatternProviderLogicAccessor;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.patternprovider.InsertOnlyPatternProviderReturnInventory;
import com.moakiee.ae2lt.packaged.patternprovider.PatternProviderPowerCost;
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
 *       schedule.</li>
 *   <li><b>Auto-return.</b> Real lanes retain the 20-tick sweep and pre-dispatch collection.
 *       Virtual lanes never store outputs in the world.</li>
 * </ul>
 */
public class PackagedPatternProviderLogic extends StablePatternProviderLogic
        implements com.moakiee.thunderbolt.api.crafting.batch.IBatchCraftingProvider {

    private static final String TAG_BATCH_INPUTS = "ae2ltpp_batch_inputs";

    /** Output polling interval. */
    private static final int AUTO_RETURN_INTERVAL_TICKS = GRID_TICK_MAX;

    private final PackagedPatternProviderBlockEntity host;
    private final ProviderLanes lanes;
    private final InsertOnlyPatternProviderReturnInventory paidReturns;
    private final PatternBindingTable bindingTable = new PatternBindingTable();
    private final LaneCooldownTable cooldownTable = new LaneCooldownTable();
    private final PendingBatchInputs pendingBatchInputs = new PendingBatchInputs();
    private final PendingOutputBuffer pendingOutputs = new PendingOutputBuffer();
    private final ProviderBatchDispatcher batches;
    private final ProviderOutputDelivery outputs;

    /** Round-robin cursor across real candidates within a single binding. */
    private int realPushRoundRobin;

    /** Last regular discovery tick; MIN_VALUE forces first run. */
    private long lastAutoReturnTick = Long.MIN_VALUE;

    public PackagedPatternProviderLogic(IManagedGridNode mainNode, PackagedPatternProviderBlockEntity host) {
        super(mainNode, host);
        this.host = host;
        this.lanes = new ProviderLanes(host, this::getValidConnections);
        this.paidReturns = new InsertOnlyPatternProviderReturnInventory(getInternalReturnInv(), this);
        this.outputs = new ProviderOutputDelivery(
                host, pendingOutputs, paidReturns, getActionSource(), this::onReturnInventoryChanged
        );
        this.batches = new ProviderBatchDispatcher(
                this, lanes, cooldownTable, pendingBatchInputs, outputs, getActionSource()
        );
    }

    PackagedPatternProviderBlockEntity packagedHost() {
        return host;
    }

    void returnSurplus(AEItemKey key, long amount) {
        outputs.enqueue(List.of(new GenericStack(key, amount)));
    }

    public InsertOnlyPatternProviderReturnInventory getPaidReturns() {
        return paidReturns;
    }

    public record MachineRecognition(int count, Component names) {}

    public MachineRecognition getMachineRecognition() {
        return lanes.recognition();
    }

    private void invalidateBindings() {
        bindingTable.invalidateAll();
        lastAutoReturnTick = Long.MIN_VALUE;
    }

    @Override
    public void updatePatterns() {
        super.updatePatterns();
        invalidateBindings();
    }

    @Override
    public void onNeighborChanged() {
        lanes.invalidateNeighbors();
        invalidateBindings();
        cooldownTable.clear();
        super.onNeighborChanged();
    }

    @Override
    public void onHostStateChanged() {
        invalidateBindings();
        pruneStaleLaneState();
        super.onHostStateChanged();
    }

    /**
     * Wipes every cached binding so the next push re-runs {@code bind()}.
     */
    public void onRecipesReloaded() {
        invalidateBindings();
    }

    /**
     * Hook called by the BlockEntity when the packaged core slot is edited.
     * The set of unlock-able adapter ids may have changed, so every cached
     * binding (which encodes the per-candidate "is this core sufficient?"
     * decision implicitly) needs to be recomputed on next push.
     */
    public void onAdapterSlotChanged() {
        invalidateBindings();
        cooldownTable.clear();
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

    @Override
    public long getBatchCapacity(IPatternDetails details) {
        if (!getGridNode().isActive() || isBusy() || getCraftingLockedReason() != LockCraftingMode.NONE) {
            return 0;
        }
        var core = host.getInstalledAdapterStack();
        if (core.getItem() instanceof ResonantPackagedCoreItem) {
            return ResonantPackagedCoreItem.layout(core) != null && getAvailablePatterns().contains(details)
                    && ResonantPatternAccess.read(details) != null ? 1 : 0;
        }
        if (PackagedCoreBootstrap.isCorePattern(details)
                || !BatchCopies.eligible(details) || !batchControlsAllowDispatch()) {
            return 1;
        }
        if (!getAvailablePatterns().contains(details) || !(host.getLevel() instanceof ServerLevel level)) {
            return 0;
        }
        long tick = level.getGameTime();
        var binding = getOrComputeBinding(level, details, tick);
        return batches.capacity(level, binding, tick);
    }

    @Override
    public long pushBatch(IPatternDetails pattern, KeyCounter[] oneCopyTemplate, long maxCraft) {
        if (maxCraft <= 0) {
            return 0;
        }
        if (oneCopyTemplate == null) {
            return maxCraft;
        }
        if (PackagedCoreBootstrap.isCorePattern(pattern)
                || host.getInstalledAdapterStack().getItem() instanceof ResonantPackagedCoreItem) {
            return pushPattern(pattern, BatchCopies.copy(oneCopyTemplate)) ? maxCraft - 1 : maxCraft;
        }
        if (!BatchCopies.eligible(pattern) || !batchControlsAllowDispatch()
                || !getGridNode().isActive() || isBusy() || getCraftingLockedReason() != LockCraftingMode.NONE
                || !getAvailablePatterns().contains(pattern) || !(host.getLevel() instanceof ServerLevel level)) {
            return maxCraft;
        }

        double cost = PatternProviderPowerCost.totalCost(oneCopyTemplate);
        if (!Double.isFinite(cost) || cost < 0) {
            return maxCraft;
        }
        long tick = level.getGameTime();
        var offer = new ProviderBatchDispatcher.BatchOffer(
                level, tick, pattern, oneCopyTemplate, getGridNode().getGrid(), cost
        );
        return batches.dispatch(offer, getOrComputeBinding(level, pattern, tick), maxCraft);
    }

    void collectBeforeBatch(MultiblockAdapter adapter, LaneEnv env) {
        collectOutputs(adapter, env.level(), env.pos(), getOrBuildOutputFilter());
    }

    /** After accepting inputs, a failed notification or energy debit must never trigger a CPU refund. */
    void finishPush(ServerLevel level, IPatternDetails pattern, IGrid grid, double cost) {
        try {
            PatternProviderPowerCost.consumeRaw(grid, cost);
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Energy debit unconfirmed for accepted craft: %s", failure);
        }
        try {
            recordSuccessfulPush(pattern);
            if (pendingBatchInputs.hasPending()) {
                batches.deliverPendingInputs(level);
            }
        } catch (RuntimeException | LinkageError failure) {
            appeng.core.AELog.warn("[ae2ltpp] Accepted craft could not finish bookkeeping: %s", failure);
        }
        onReturnInventoryChanged();
    }

    @Override
    public void writeToNBT(ValueOutput output) {
        super.writeToNBT(output);
        CompoundTag tag = ValueIO.writableTag(output);
        HolderLookup.Provider registries = host.getLevel() != null
                ? host.getLevel().registryAccess() : net.minecraft.core.RegistryAccess.EMPTY;
        tag.put(TAG_BATCH_INPUTS, pendingBatchInputs.writeToNBT(registries));
        outputs.writeToNBT(tag, registries);
    }

    @Override
    public void readFromNBT(ValueInput input) {
        super.readFromNBT(input);
        CompoundTag tag = ValueIO.readableTag(input);
        HolderLookup.Provider registries = input.lookup();
        pendingBatchInputs.readFromNBT(tag.getListOrEmpty(TAG_BATCH_INPUTS), registries);
        outputs.readFromNBT(tag, registries);
        resetDispatchState();
    }

    @Override
    public void addDrops(List<ItemStack> drops) {
        super.addDrops(drops);
        outputs.addDrops(drops);
        for (var delivery : pendingBatchInputs.snapshot()) {
            delivery.stack().what().addDrops(delivery.stack().amount(), drops, host.getLevel(), host.getBlockPos());
        }
    }

    @Override
    public void clearContent() {
        super.clearContent();
        outputs.clear();
        pendingBatchInputs.clear();
        resetDispatchState();
    }

    private void resetDispatchState() {
        invalidateBindings();
        cooldownTable.clear();
        batches.clearLimits();
    }

    // ===== Push path =====

    @Override
    public boolean pushPattern(IPatternDetails patternDetails, KeyCounter[] inputHolder) {
        if (pendingBatchInputs.hasPending()) {
            return false;
        }
        if (!getGridNode().isActive()) {
            return false;
        }
        if (!getAvailablePatterns().contains(patternDetails)) {
            return false;
        }
        if (getCraftingLockedReason() != LockCraftingMode.NONE) {
            return false;
        }

        var level = host.getLevel();
        if (!(level instanceof ServerLevel sl)) {
            return false;
        }

        double cost = PatternProviderPowerCost.totalCost(inputHolder);
        var grid = getGridNode().getGrid();
        if (!PatternProviderPowerCost.canAfford(grid, cost)) {
            return false;
        }

        if (PackagedCoreBootstrap.isCorePattern(patternDetails)
                && host.getCoreOrder().acceptUpgrade(sl, patternDetails, inputHolder, pendingOutputs)) {
            finishPush(sl, patternDetails, grid, cost);
            return true;
        }

        long gameTick = sl.getGameTime();
        var core = host.getInstalledAdapterStack();
        if (core.getItem() instanceof ResonantPackagedCoreItem) {
            var layout = ResonantPackagedCoreItem.layout(core);
            if (layout == null || !acceptResonant(sl, layout, patternDetails, inputHolder)) {
                return false;
            }
        } else {
            var binding = getOrComputeBinding(sl, patternDetails, gameTick);
            if (!binding.isMatched()) {
                return false;
            }
            if (!batches.tryVirtualPush(sl, patternDetails, inputHolder, binding, gameTick)
                    && !tryRealDispatch(sl, patternDetails, inputHolder, binding, gameTick)) {
                return false;
            }
        }
        finishPush(sl, patternDetails, grid, cost);
        return true;
    }

    private boolean acceptResonant(
            ServerLevel level,
            ResonantLayout layout,
            IPatternDetails pattern,
            KeyCounter[] inputs
    ) {
        var data = ResonantPatternAccess.read(pattern);
        if (data == null) {
            return false;
        }
        var anchors = lanes.resonantAnchors(level, layout, level.getGameTime());
        for (int i = 0; i < anchors.size(); i++) {
            int index = Math.floorMod(realPushRoundRobin + i, anchors.size());
            var anchor = anchors.get(index);
            var deliveries = ResonantDispatch.plan(layout, data, inputs, anchor, host.getBlockPos());
            if (deliveries == null) {
                continue;
            }
            try {
                var keys = ((PatternProviderLogicAccessor) this).ae2ltpp$getPatternInputs();
                if (!ResonantDispatch.canInsertAll(anchor.level(), deliveries, getActionSource(), isBlocking(), keys)) {
                    continue;
                }
            } catch (RuntimeException | LinkageError failure) {
                appeng.core.AELog.warn("[ae2ltpp] Resonant target simulation failed: %s", failure);
                continue;
            }
            pendingBatchInputs.adopt(deliveries);
            realPushRoundRobin = (index + 1) % anchors.size();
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
        var realCandidates = ProviderLanes.realCandidates(binding);
        if (realCandidates.isEmpty()) {
            return false;
        }

        int total = realCandidates.size();
        var filter = getOrBuildOutputFilter();
        for (int i = 0; i < total; i++) {
            int idx = Math.floorMod(realPushRoundRobin + i, total);
            var candidate = realCandidates.get(idx);

            if (!cooldownTable.isReady(candidate.lane(), gameTick)) {
                continue;
            }
            var env = lanes.resolve(level, candidate);
            if (env == null) {
                cooldownTable.recordFailure(candidate.lane(), gameTick);
                continue;
            }

            // OFF means the provider must not pull completed products from the
            // machine. Previously this pre-dispatch cleanup ran unconditionally,
            // which made auto-return effectively active even while its GUI button
            // showed OFF.
            if (host.getReturnMode() == ReturnMode.AUTO) {
                collectOutputs(candidate.adapter(), env.level(), env.pos(), filter);
            }

            // 1. Cheap gate: is the machine accepting?
            if (!candidate.adapter().canDispatch(env.level(), env.pos(), candidate.handle())) {
                cooldownTable.recordFailure(candidate.lane(), gameTick);
                continue;
            }

            // 2. Build and execute the plan
            var plan = candidate.adapter().planWithBinding(
                    env.level(), env.pos(), pattern, inputs, candidate.handle(),
                    getActionSource(), host);
            boolean success = plan != null
                    && DispatchExecutor.execute(plan, getActionSource(), outputs::enqueue).success();
            if (!success) {
                cooldownTable.recordFailure(candidate.lane(), gameTick);
                continue;
            }

            cooldownTable.recordSuccess(candidate.lane());
            realPushRoundRobin = (idx + 1) % total;
            return true;
        }
        return false;
    }

    // ===== Tick =====

    // Keep the grid awake until the trailing partial batch has flushed.
    @Override
    public boolean hasAnyTickWork() {
        return super.hasAnyTickWork() || pendingOutputs.hasPending() || pendingBatchInputs.hasPending();
    }

    @Override
    protected boolean canDelayTick() {
        // The grid may wait a full polling interval only immediately after an idle sweep.
        return !pendingOutputs.hasPending() && !pendingBatchInputs.hasPending() && getInternalReturnInv().isEmpty()
                && host.getReturnMode() == ReturnMode.AUTO && host.getLevel() instanceof ServerLevel level
                && lastAutoReturnTick == level.getGameTime();
    }

    @Override
    public void tickAutoReturn() {
        if (!hasAnyTickWork()) {
            return;
        }

        var level = host.getLevel();
        if (!(level instanceof ServerLevel sl)) {
            return;
        }
        long gameTick = sl.getGameTime();

        if (pendingBatchInputs.hasPending() && getGridNode().isActive()) {
            batches.deliverPendingInputs(sl);
        }

        outputs.tick(sl, gameTick);

        if (host.getReturnMode() != ReturnMode.AUTO || !getGridNode().isActive()) {
            return;
        }

        if (lastAutoReturnTick == Long.MIN_VALUE
                || gameTick - lastAutoReturnTick >= AUTO_RETURN_INTERVAL_TICKS) {
            runAutoReturnTick(sl, gameTick);
            lastAutoReturnTick = gameTick;
        }
    }

    private void runAutoReturnTick(ServerLevel level, long gameTick) {
        var filter = getOrBuildOutputFilter();
        if (filter.isEmpty()) {
            return;
        }

        var core = host.getInstalledAdapterStack();
        if (core.getItem() instanceof ResonantPackagedCoreItem) {
            var layout = ResonantPackagedCoreItem.layout(core);
            if (layout != null && !pendingBatchInputs.hasPending()) {
                for (var anchor : lanes.resonantAnchors(level, layout, gameTick)) {
                    try {
                        ResonantDispatch.extractOutputs(
                                layout, anchor, host.getBlockPos(), filter, getActionSource(),
                                stack -> outputs.enqueue(List.of(stack))
                        );
                    } catch (RuntimeException | LinkageError failure) {
                        appeng.core.AELog.warn("[ae2ltpp] Resonant output collection stopped: %s", failure);
                    }
                }
            }
            return;
        }

        lanes.visitMachines(level, gameTick, (adapter, world, pos, lane) -> {
            if (!(adapter instanceof VirtualCraftingAdapter)) {
                collectOutputs(adapter, world, pos, filter);
            }
        });
    }

    private void collectOutputs(MultiblockAdapter adapter, ServerLevel level, BlockPos pos, AllowedOutputFilter filter) {
        outputs.deliverExtracted(adapter.extractOutputs(level, pos, filter, getActionSource(), host));
    }

    // ===== Binding =====

    private PatternBinding getOrComputeBinding(ServerLevel level, IPatternDetails pattern, long gameTick) {
        bindingTable.refreshRecipes(level.recipeAccess().recipeMap());
        var existing = bindingTable.getFresh(pattern, gameTick);
        if (existing != null) {
            return existing;
        }
        var fresh = lanes.bind(level, pattern, gameTick);
        bindingTable.put(pattern, fresh);
        return fresh;
    }

    private void pruneStaleLaneState() {
        var active = lanes.activeKeys();
        cooldownTable.retainAll(active);
        batches.pruneLimits(active);
    }
}
