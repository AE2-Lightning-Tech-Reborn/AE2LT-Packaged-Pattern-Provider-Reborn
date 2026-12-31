package com.moakiee.ae2lt.packaged.logic;

import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import appeng.api.crafting.IPatternDetails;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;

import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.multiblock.BindingSpecAware;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapterRegistry;
import com.moakiee.ae2lt.packaged.logic.multiblock.NeighborMainBlockIndex;
import com.moakiee.ae2lt.packaged.logic.multiblock.ProviderInternalCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ProviderMode;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.WirelessConnection;

/** Physical discovery is shared by recipe binding and output collection. Only binding checks the core. */
final class ProviderLanes {
    @FunctionalInterface
    interface Connections {
        List<WirelessConnection> valid(ServerLevel level, long tick);
    }

    @FunctionalInterface
    interface MachineVisitor {
        /** Return false if a callback invalidated the current discovery pass. */
        boolean visit(MultiblockAdapter adapter, ServerLevel level, BlockPos pos, LaneKey lane);
    }

    record LaneEnv(ServerLevel level, BlockPos pos) {}

    private final PackagedPatternProviderBlockEntity host;
    private final Connections connections;
    private final NeighborMainBlockIndex neighbors;

    ProviderLanes(PackagedPatternProviderBlockEntity host, Connections connections) {
        this.host = host;
        this.connections = connections;
        neighbors = new NeighborMainBlockIndex(host.getBlockPos());
    }

    void invalidateNeighbors() {
        neighbors.invalidate();
    }

    void visitMachines(ServerLevel level, long tick, MachineVisitor visitor) {
        if (host.getProviderMode() == ProviderMode.NORMAL) {
            for (var face : neighbors.adapterFaces(level)) {
                var adapter = neighbors.getAdapter(face);
                if (adapter != null && !visitor.visit(adapter, level, host.getBlockPos().relative(face),
                        new LaneKey.FaceLane(face))) return;
            }
            return;
        }
        var server = level.getServer();
        for (var connection : connections.valid(level, tick)) {
            var targetLevel = server.getLevel(connection.dimension());
            var pos = connection.pos();
            if (targetLevel == null || !targetLevel.isLoaded(pos)) continue;
            // Block-only targets are valid even without a block entity.
            var adapter = MultiblockAdapterRegistry.find(targetLevel, pos, targetLevel.getBlockEntity(pos));
            if (adapter != null && !visitor.visit(adapter, targetLevel, pos, new LaneKey.ConnLane(connection))) return;
        }
    }

    enum Resolution {
        VALID,
        UNAVAILABLE,
        STALE
    }

    PatternBinding bind(ServerLevel level, IPatternDetails pattern, long tick) {
        var candidates = new ArrayList<LaneCandidate>();
        var boundBlocks = new ArrayList<Block>();
        var installed = host.getInstalledAdapterStack();
        for (var adapter : MultiblockAdapterRegistry.activeAdapters()) {
            if (!(adapter instanceof ProviderInternalCraftingAdapter internal)
                    || !PackagedCoreDispatch.canBind(adapter, level, host.getBlockPos(), installed, null)) continue;
            var result = adapter.bind(level, host.getBlockPos(), pattern);
            if (result != null && result.mode() == BindingMode.VIRTUAL) {
                candidates.add(new LaneCandidate(new LaneKey.InternalLane(internal.internalLaneId()),
                        adapter, result.handle(), result.mode()));
                boundBlocks.add(null);
                // One combined-core lane even when multiple mods offer this conversion.
                break;
            }
        }

        visitMachines(level, tick, (machine, world, pos, lane) -> {
            var adapter = machine.forCore(world, pos, installed);
            if (!PackagedCoreDispatch.canBind(adapter, world, pos, installed, pattern)) return true;
            var result = adapter.bind(world, pos, pattern);
            if (result != null) {
                candidates.add(new LaneCandidate(lane, adapter, result.handle(), result.mode()));
                var state = world.getBlockState(pos);
                boundBlocks.add(state != null ? state.getBlock() : null);
            }
            return true;
        });
        return candidates.isEmpty() ? PatternBinding.unmatched(tick) : new PatternBinding(candidates, tick, boundBlocks);
    }

    /**
     * Checks whether any cached candidate in {@code binding} has undergone a structural/spec
     * change (such as an in-place wireless target replacement). Unloaded chunks return
     * {@link Resolution#UNAVAILABLE} and never trigger invalidation or rebinding.
     */
    boolean hasStaleCandidate(ServerLevel providerLevel, PatternBinding binding) {
        var candidates = binding.candidates();
        for (int i = 0; i < candidates.size(); i++) {
            if (checkCandidate(providerLevel, candidates.get(i), binding.boundBlock(i)) == Resolution.STALE) {
                return true;
            }
        }
        return false;
    }

    Resolution checkCandidate(ServerLevel providerLevel, LaneCandidate candidate, @Nullable Block expectedBlock) {
        var lane = candidate.lane();
        var pos = lane.position(host.getBlockPos());
        if (lane instanceof LaneKey.InternalLane internalLane) {
            if (!(candidate.adapter() instanceof ProviderInternalCraftingAdapter internal)
                    || !internal.internalLaneId().equals(internalLane.adapterId())
                    || !PackagedCoreDispatch.canBind(candidate.adapter(), providerLevel, pos, host.getInstalledAdapterStack(), null)) {
                return Resolution.STALE;
            }
            return Resolution.VALID;
        }
        var level = lane.isLocal() ? providerLevel
                : providerLevel.getServer().getLevel(lane.dimension(providerLevel.dimension()));
        if (level == null || !level.isLoaded(pos)) {
            return Resolution.UNAVAILABLE;
        }
        if (expectedBlock != null) {
            var state = level.getBlockState(pos);
            if (state == null || state.getBlock() != expectedBlock) {
                return Resolution.STALE;
            }
        }
        var be = level.getBlockEntity(pos);
        if (!candidate.adapter().recognizesMain(level, pos, be)) {
            return Resolution.STALE;
        }
        if (candidate.adapter() instanceof BindingSpecAware specAware
                && !specAware.matchesBindingSpec(level, pos, be, candidate.handle())) {
            return Resolution.STALE;
        }
        return Resolution.VALID;
    }

    /** A cached binding never authorizes a push into a replaced block or unloaded chunk. */
    @Nullable
    LaneEnv resolve(ServerLevel providerLevel, LaneCandidate candidate) {
        var lane = candidate.lane();
        var pos = lane.position(host.getBlockPos());
        if (lane instanceof LaneKey.InternalLane internalLane) {
            if (!(candidate.adapter() instanceof ProviderInternalCraftingAdapter internal)
                    || !internal.internalLaneId().equals(internalLane.adapterId())
                    || !PackagedCoreDispatch.canBind(candidate.adapter(), providerLevel, pos, host.getInstalledAdapterStack(), null)) {
                return null;
            }
            return new LaneEnv(providerLevel, pos);
        }
        var level = lane.isLocal() ? providerLevel
                : providerLevel.getServer().getLevel(lane.dimension(providerLevel.dimension()));
        if (level == null || !level.isLoaded(pos)) return null;
        var be = level.getBlockEntity(pos);
        if (!candidate.adapter().recognizesMain(level, pos, be)) return null;
        if (candidate.adapter() instanceof BindingSpecAware specAware
                && !specAware.matchesBindingSpec(level, pos, be, candidate.handle())) {
            return null;
        }
        return new LaneEnv(level, pos);
    }
}
