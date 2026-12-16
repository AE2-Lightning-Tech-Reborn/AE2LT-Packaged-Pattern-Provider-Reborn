package com.moakiee.ae2lt.packaged.logic;

import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import appeng.api.crafting.IPatternDetails;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;

import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.item.MultiblockAdapterItem;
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
        void visit(MultiblockAdapter adapter, ServerLevel level, BlockPos pos, LaneKey lane);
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
                if (adapter != null) visitor.visit(adapter, level, host.getBlockPos().relative(face),
                        new LaneKey.FaceLane(face));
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
            if (adapter != null) visitor.visit(adapter, targetLevel, pos, new LaneKey.ConnLane(connection));
        }
    }

    PatternBinding bind(ServerLevel level, IPatternDetails pattern, long tick) {
        var candidates = new ArrayList<LaneCandidate>();
        var installed = host.getInstalledAdapterStack();
        for (var adapter : MultiblockAdapterRegistry.activeAdapters()) {
            if (!(adapter instanceof ProviderInternalCraftingAdapter internal)
                    || !unlocked(adapter, level, host.getBlockPos(), installed, null)) continue;
            var result = adapter.bind(level, host.getBlockPos(), pattern);
            if (result != null && result.mode() == BindingMode.VIRTUAL) {
                candidates.add(new LaneCandidate(new LaneKey.InternalLane(internal.internalLaneId()),
                        adapter, result.handle(), result.mode()));
                // One combined-core lane even when multiple mods offer this conversion.
                break;
            }
        }

        visitMachines(level, tick, (machine, world, pos, lane) -> {
            var adapter = machine.forCore(world, pos, installed);
            if (!unlocked(adapter, world, pos, installed, pattern)) return;
            var result = adapter.bind(world, pos, pattern);
            if (result != null) candidates.add(new LaneCandidate(lane, adapter, result.handle(), result.mode()));
        });
        return candidates.isEmpty() ? PatternBinding.unmatched(tick) : new PatternBinding(candidates, tick);
    }

    private static boolean unlocked(MultiblockAdapter adapter, ServerLevel level, BlockPos pos,
                                    ItemStack installed, @Nullable IPatternDetails bootstrapPattern) {
        var required = adapter.requiredAdapterId(level, pos);
        return required == null || MultiblockAdapterItem.stackCovers(installed, required)
                || (bootstrapPattern != null && PackagedCoreBootstrap.allows(bootstrapPattern, required));
    }

    /** A cached binding never authorizes a push into a replaced block or unloaded chunk. */
    @Nullable
    LaneEnv resolve(ServerLevel providerLevel, LaneCandidate candidate) {
        var lane = candidate.lane();
        var pos = lane.position(host.getBlockPos());
        if (lane instanceof LaneKey.InternalLane internalLane) {
            if (!(candidate.adapter() instanceof ProviderInternalCraftingAdapter internal)
                    || !internal.internalLaneId().equals(internalLane.adapterId())
                    || !unlocked(candidate.adapter(), providerLevel, pos, host.getInstalledAdapterStack(), null)) {
                return null;
            }
            return new LaneEnv(providerLevel, pos);
        }
        var level = lane.isLocal() ? providerLevel
                : providerLevel.getServer().getLevel(lane.dimension(providerLevel.dimension()));
        if (level == null || !level.isLoaded(pos)
                || !candidate.adapter().recognizesMain(level, pos, level.getBlockEntity(pos))) return null;
        return new LaneEnv(level, pos);
    }

    /** Preserve real-only round-robin indices without copying homogeneous bindings on every push. */
    static List<LaneCandidate> realCandidates(PatternBinding binding) {
        var candidates = binding.candidates();
        int real = 0;
        for (var candidate : candidates) if (candidate.mode() == BindingMode.REAL) real++;
        if (real == candidates.size()) return candidates;
        if (real == 0) return List.of();
        var filtered = new ArrayList<LaneCandidate>(real);
        for (var candidate : candidates) if (candidate.mode() == BindingMode.REAL) filtered.add(candidate);
        return filtered;
    }
}
