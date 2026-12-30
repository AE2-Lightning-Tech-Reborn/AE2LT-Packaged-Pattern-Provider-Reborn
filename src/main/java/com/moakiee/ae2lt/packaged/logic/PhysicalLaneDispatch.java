package com.moakiee.ae2lt.packaged.logic;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.IGrid;
import appeng.api.stacks.KeyCounter;

import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic.DispatchAccess;
import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic.LaneEnv;
import com.moakiee.ae2lt.packaged.logic.multiblock.ControllerRouting;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchExecutor;
import com.moakiee.ae2lt.packaged.logic.multiblock.InputBatchCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapterRegistry;
import com.moakiee.ae2lt.packaged.logic.multiblock.NeighborMainBlockIndex;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BatchCopies;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCooldownTable;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneRateLimiter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs.Delivery;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.patternprovider.PatternProviderPowerCost;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ProviderMode;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ReturnMode;

/**
 * Provider-local physical lane selection, native input probing and return discovery.
 * Standard lanes execute an adapter plan. A controller can opt into shared-port scheduling
 * independently of the exact-receipt capability for batch sizing.
 */
final class PhysicalLaneDispatch {
    private final DispatchAccess access;
    private final NeighborMainBlockIndex neighbors;
    private final ControllerDispatch controllers;
    private final LaneCooldownTable cooldown = new LaneCooldownTable();
    private final LaneRateLimiter inputBatchLimiter = new LaneRateLimiter(BatchCopies.MAX_PER_LANE);

    PhysicalLaneDispatch(DispatchAccess access, NeighborMainBlockIndex neighbors) {
        this.access = access;
        this.neighbors = neighbors;
        controllers = new ControllerDispatch(access);
    }

    void resetScheduling() {
        controllers.reset();
    }

    void clearCooldowns() {
        cooldown.clear();
    }

    void clearLimiter() {
        inputBatchLimiter.clear();
    }

    void retainAll(Set<LaneKey> active) {
        cooldown.retainAll(active);
        inputBatchLimiter.retainAll(active);
    }

    static BlockPos machinePosition(MultiblockAdapter adapter, ServerLevel level, BlockPos pos) {
        return adapter instanceof ControllerRouting grouped ? grouped.controllerPosition(level, pos) : pos;
    }

    @Nullable
    private ControllerDispatch.Request request(LaneCandidate candidate, IPatternDetails pattern, LaneEnv env) {
        return candidate.adapter() instanceof ControllerRouting grouped
                ? controllers.request(grouped, env, pattern) : null;
    }

    private boolean ready(LaneCandidate candidate, @Nullable ControllerDispatch.Request request, long tick) {
        return request == null ? cooldown.isReady(candidate.lane(), tick) : controllers.ready(request, tick);
    }

    private void failed(LaneCandidate candidate, @Nullable ControllerDispatch.Request request, long tick) {
        if (request == null) cooldown.recordFailure(candidate.lane(), tick);
        else controllers.failed(request, tick);
    }

    private void succeeded(LaneCandidate candidate, @Nullable ControllerDispatch.Request request, long tick) {
        if (request == null) cooldown.recordSuccess(candidate.lane());
        else controllers.wake((ControllerRouting) candidate.adapter(), request, tick);
    }

    long capacity(ServerLevel level, LaneCandidate candidate, IPatternDetails pattern, long tick) {
        if (!(candidate.adapter() instanceof InputBatchCraftingAdapter adapter)) return -1;
        var env = access.resolve(level, candidate);
        if (env == null) return 0;
        var request = request(candidate, pattern, env);
        if (!ready(candidate, request, tick)) return 0;
        if (adapter.canDispatch(env.level(), env.pos(), candidate.handle())) {
            return inputBatchLimiter.remaining(candidate.lane(), tick);
        }
        failed(candidate, request, tick);
        return 0;
    }

    private void collectBeforePush(MultiblockAdapter adapter, LaneEnv env) {
        // Controllers have a separate poll schedule. OFF must also suppress pre-dispatch pulls.
        if (!(adapter instanceof ControllerRouting) && access.host().getReturnMode() == ReturnMode.AUTO) {
            access.collect(adapter.extractOutputs(env.level(), env.pos(), access.outputFilter(),
                    access.source(), access.scope()));
        }
    }

    int acceptBatch(ServerLevel level, LaneCandidate candidate, LaneEnv env, IPatternDetails pattern,
            KeyCounter[] oneCopyTemplate, long remaining, long tick, IGrid grid, double oneCopyCost) {
        if (!(candidate.adapter() instanceof InputBatchCraftingAdapter adapter)) return 0;
        var request = request(candidate, pattern, env);
        if (!ready(candidate, request, tick)) return 0;
        if (!adapter.canDispatch(env.level(), env.pos(), candidate.handle())) {
            failed(candidate, request, tick);
            return 0;
        }
        collectBeforePush(adapter, env);
        var plan = adapter.planWithBinding(env.level(), env.pos(), pattern,
                BatchCopies.copy(oneCopyTemplate), candidate.handle(), access.source(), access.scope());
        var ports = PendingBatchInputs.prepare(plan, adapter);
        if (ports.isEmpty()) {
            failed(candidate, request, tick);
            return 0;
        }
        int maximum = (int) Math.min(remaining, inputBatchLimiter.remaining(candidate.lane(), tick));
        int copies = fittingCopies(level, adapter, ports, maximum, grid, oneCopyCost);
        if (copies <= 0) {
            failed(candidate, request, tick);
            return 0;
        }
        if (!inputBatchLimiter.tryAcquire(candidate.lane(), tick, copies)) return 0;
        // The provider owns every accepted port before the first MODULATE. No callbacks
        // may run between adoption and the caller recording the accepted count.
        var accepted = copies == 1 ? ports : PendingBatchInputs.scale(ports, copies);
        succeeded(candidate, request, tick);
        access.adopt(accepted);
        return copies;
    }

    private int fittingCopies(ServerLevel level, InputBatchCraftingAdapter adapter,
            List<Delivery> ports, int maximum, IGrid grid, double oneCopyCost) {
        if (adapter.hasExactBatchInputReceipts()) {
            int affordable = PatternProviderPowerCost.affordableCopies(grid, oneCopyCost, maximum);
            return PendingBatchInputs.fittingByReceipt(ports, affordable,
                    delivery -> adapter.batchInputAmountLimit(delivery.stack()),
                    delivery -> access.insert(level, delivery, Actionable.SIMULATE));
        }
        // Preserve probe order for integrations without exact partial-receipt semantics.
        return BatchCopies.fitting(maximum, n -> {
            if (!PatternProviderPowerCost.canAfford(grid, oneCopyCost * n)) return false;
            try {
                for (var port : ports) {
                    var delivery = port.withAmount(Math.multiplyExact(port.stack().amount(), n));
                    if (access.insert(level, delivery, Actionable.SIMULATE) < delivery.stack().amount()) return false;
                }
                return true;
            } catch (ArithmeticException overflow) { return false; }
        });
    }

    boolean trySingle(ServerLevel level, IPatternDetails pattern, KeyCounter[] inputs,
            PatternBinding binding, long tick) {
        var candidates = binding.candidates();
        int total = 0;
        for (var candidate : candidates) {
            if (candidate.mode() == BindingMode.REAL) total++;
        }
        if (total == 0) return false;
        // The cursor is a real-lane ordinal, even if virtual lanes are interleaved.
        int first = Math.floorMod(access.cursor, total);
        int start = 0;
        for (int skip = first; skip > 0; start++) {
            if (candidates.get(start).mode() == BindingMode.REAL) skip--;
        }
        int ordinal = first;
        for (int visited = 0; visited < candidates.size(); visited++) {
            var candidate = candidates.get(start);
            if (++start == candidates.size()) start = 0;
            if (candidate.mode() != BindingMode.REAL) continue;
            if (++ordinal == total) ordinal = 0;
            var env = access.resolve(level, candidate);
            if (env == null) {
                if (!(candidate.adapter() instanceof ControllerRouting) && cooldown.isReady(candidate.lane(), tick)) {
                    cooldown.recordFailure(candidate.lane(), tick);
                }
                continue;
            }
            var request = request(candidate, pattern, env);
            if (!ready(candidate, request, tick)) continue;
            if (!execute(level, candidate, env, pattern, inputs)) {
                failed(candidate, request, tick);
                continue;
            }
            access.cursor = ordinal;
            succeeded(candidate, request, tick);
            return true;
        }
        return false;
    }

    private boolean execute(ServerLevel level, LaneCandidate candidate, LaneEnv env,
            IPatternDetails pattern, KeyCounter[] inputs) {
        var adapter = candidate.adapter();
        collectBeforePush(adapter, env);
        if (!adapter.canDispatch(env.level(), env.pos(), candidate.handle())) return false;
        if (adapter instanceof ControllerRouting grouped && controllers.blocked(grouped, env)) return false;
        var plan = adapter.planWithBinding(env.level(), env.pos(), pattern, inputs, candidate.handle(),
                access.source(), access.scope());
        if (plan == null) return false;
        if (adapter instanceof ControllerRouting && adapter instanceof InputBatchCraftingAdapter batch) {
            var ports = PendingBatchInputs.prepare(plan, batch);
            if (ports.isEmpty()) return false;
            for (var port : ports) {
                if (access.insert(level, port, Actionable.SIMULATE) < port.stack().amount()) return false;
            }
            access.adopt(ports);
            return true;
        }
        return DispatchExecutor.execute(plan, access.source(), access::enqueue).success();
    }

    long nextPollTick() {
        return controllers.nextPollTick();
    }

    void collectOutputs(ServerLevel level, long tick, boolean regularDue) {
        var filter = access.outputFilter();
        if (filter.isEmpty()) {
            controllers.clearReturns();
            return;
        }
        if (!regularDue) {
            controllers.pollDue(level, filter, tick);
            return;
        }
        long generation = controllers.generation();
        var seen = new HashSet<ControllerDispatch.Target>();
        if (access.host().getProviderMode() == ProviderMode.NORMAL) {
            for (var face : neighbors.adapterFaces(level)) {
                var adapter = neighbors.getAdapter(face);
                if (adapter == null || adapter instanceof VirtualCraftingAdapter) continue;
                poll(adapter, level, access.host().getBlockPos().relative(face), filter, tick, seen);
                if (generation != controllers.generation()) return;
            }
        } else {
            for (var conn : access.connections(level, tick)) {
                var dest = level.getServer().getLevel(conn.dimension());
                if (dest == null || !dest.isLoaded(conn.pos())) continue;
                var adapter = MultiblockAdapterRegistry.find(dest, conn.pos(), dest.getBlockEntity(conn.pos()));
                if (adapter == null || adapter instanceof VirtualCraftingAdapter) continue;
                poll(adapter, dest, conn.pos(), filter, tick, seen);
                if (generation != controllers.generation()) return;
            }
        }
        controllers.retainAll(seen);
    }

    private void poll(MultiblockAdapter adapter, ServerLevel level, BlockPos pos,
            AllowedOutputFilter filter, long tick, Set<ControllerDispatch.Target> seen) {
        if (adapter instanceof ControllerRouting grouped) {
            controllers.discover(grouped, level, pos, filter, tick, seen);
            return;
        }
        var outputs = adapter.extractOutputs(level, pos, filter, access.source(), access.scope());
        if (!outputs.isEmpty()) access.collect(outputs);
    }
}
