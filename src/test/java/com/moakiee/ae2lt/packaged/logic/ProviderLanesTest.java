package com.moakiee.ae2lt.packaged.logic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapterRegistry;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingResult;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ProviderMode;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.WirelessConnection;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding;

class ProviderLanesTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        try (var loading = mockStatic(LoadingModList.class)) {
            var list = mock(LoadingModList.class);
            loading.when(LoadingModList::get).thenReturn(list);
            when(list.getModFiles()).thenReturn(List.of());
            Bootstrap.bootStrap();
        }
    }

    @Test
    void discoveryAndBindingShareLocalAndWirelessTargetsButDispatchRechecksTheWorld() {
        var host = mock(PackagedPatternProviderBlockEntity.class);
        var local = mock(ServerLevel.class);
        var remote = mock(ServerLevel.class);
        var server = mock(MinecraftServer.class);
        var adapter = mock(MultiblockAdapter.class);
        var machine = mock(MultiblockAdapter.class);
        var pattern = mock(IPatternDetails.class);
        var pos = BlockPos.ZERO.east();
        var connection = new WirelessConnection(Level.NETHER, pos, Direction.DOWN);
        when(host.getBlockPos()).thenReturn(BlockPos.ZERO);
        when(host.getInstalledAdapterStack()).thenReturn(ItemStack.EMPTY);
        when(local.getServer()).thenReturn(server);
        when(server.getLevel(Level.NETHER)).thenReturn(remote);
        var lanes = new ProviderLanes(host, (provider, tick) -> List.of(connection));
        try (var registry = mockStatic(MultiblockAdapterRegistry.class)) {
            for (var mode : List.of(ProviderMode.NORMAL, ProviderMode.WIRELESS)) {
                var world = mode == ProviderMode.NORMAL ? local : remote;
                LaneKey lane = mode == ProviderMode.NORMAL ? new LaneKey.FaceLane(Direction.EAST)
                        : new LaneKey.ConnLane(connection);
                when(host.getProviderMode()).thenReturn(mode);
                when(world.isLoaded(pos)).thenReturn(true);
                registry.when(() -> MultiblockAdapterRegistry.find(world, pos, null)).thenReturn(machine);
                when(machine.forCore(world, pos, ItemStack.EMPTY)).thenReturn(adapter);
                when(adapter.bind(world, pos, pattern)).thenReturn(new BindingResult("recipe", BindingMode.REAL));
                var binding = lanes.bind(local, pattern, 10);
                var candidate = new LaneCandidate(lane, adapter, "recipe", BindingMode.REAL);
                assertEquals(List.of(candidate), binding.candidates());
                var visited = new java.util.ArrayList<LaneKey>();
                lanes.visitMachines(local, 10, (found, level, at, key) -> {
                    assertSame(machine, found);
                    assertSame(world, level);
                    assertEquals(pos, at);
                    visited.add(key);
                    return true;
                });
                assertEquals(List.of(lane), visited);
                when(adapter.recognizesMain(world, pos, null)).thenReturn(true, false);
                assertEquals(new ProviderLanes.LaneEnv(world, pos), lanes.resolve(local, candidate));
                assertNull(lanes.resolve(local, candidate), "replaced block");
                when(world.isLoaded(pos)).thenReturn(false);
                assertNull(lanes.resolve(local, candidate), "unloaded chunk");
                verify(adapter, times(2)).recognizesMain(world, pos, null);
            }
        }
    }

    @Test
    void realDispatchPreservesTheBindingOrderAndSkipsVirtualLanes() {
        var adapter = mock(MultiblockAdapter.class);
        var first = new LaneCandidate(new LaneKey.FaceLane(Direction.EAST), adapter, "a", BindingMode.REAL);
        var second = new LaneCandidate(new LaneKey.FaceLane(Direction.WEST), adapter, "b", BindingMode.REAL);
        var virtual = new LaneCandidate(new LaneKey.FaceLane(Direction.NORTH), adapter, "c", BindingMode.VIRTUAL);
        var access = mock(PackagedPatternProviderLogic.DispatchAccess.class);
        var dispatch = new PhysicalLaneDispatch(access, mock(ProviderLanes.class));
        var level = mock(ServerLevel.class);
        var pattern = mock(IPatternDetails.class);
        var inputs = new KeyCounter[0];
        for (var binding : List.of(PatternBinding.unmatched(0), new PatternBinding(List.of(virtual), 0))) {
            assertFalse(dispatch.trySingle(level, pattern, inputs, binding, 0));
        }
        verifyNoInteractions(access);
        var mixed = new PatternBinding(List.of(second, virtual, first), 0);
        assertFalse(dispatch.trySingle(level, pattern, inputs, mixed, 1));
        var order = inOrder(access);
        order.verify(access).resolve(level, second);
        order.verify(access).resolve(level, first);
        verify(access, never()).resolve(level, virtual);
        assertEquals(List.of(second, virtual, first), mixed.candidates());
    }

    @Test
    void virtualDispatchCommitsOnceAndRetainsOnlyRefundsOnRejection() {
        var access = mock(PackagedPatternProviderLogic.DispatchAccess.class);
        var dispatch = new VirtualLaneDispatch(access);
        var level = mock(ServerLevel.class);
        var pattern = mock(IPatternDetails.class);
        var inputs = new KeyCounter[0];
        var adapter = mock(VirtualCraftingAdapter.class);
        var lane = new LaneCandidate(new LaneKey.FaceLane(Direction.EAST), adapter, "order", BindingMode.VIRTUAL);
        var binding = new PatternBinding(List.of(lane), 0);
        var output = new GenericStack(AEItemKey.of(Items.DIAMOND), 1);
        var refund = new GenericStack(AEItemKey.of(Items.GOLD_INGOT), 3);
        var commit = mock(VirtualCraftingResult.Commit.class);
        when(access.resolve(level, lane)).thenReturn(new ProviderLanes.LaneEnv(level, BlockPos.ZERO));
        when(adapter.planVirtualWithBinding(level, BlockPos.ZERO, pattern, inputs, "order", null))
                .thenReturn(new VirtualCraftingResult(List.of(output), commit));
        when(commit.apply(any())).thenAnswer(call -> {
            call.<java.util.function.Consumer<GenericStack>>getArgument(0).accept(refund);
            return false;
        }).thenReturn(true);

        assertFalse(dispatch.trySingle(level, pattern, inputs, binding, 1));
        verify(commit).apply(any());
        verify(access).enqueue(List.of(refund));
        verify(access, never()).enqueue(List.of(output));

        assertTrue(dispatch.trySingle(level, pattern, inputs, binding, 2));
        verify(commit, times(2)).apply(any());
        verify(access).enqueue(List.of(output));
        verify(access).enqueue(List.of(refund));
    }
}
