package com.moakiee.ae2lt.packaged.patternprovider;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Set;

import appeng.api.config.Actionable;
import appeng.api.config.PowerMultiplier;
import appeng.api.networking.IGrid;
import appeng.api.networking.IManagedGridNode;
import appeng.api.networking.energy.IEnergyService;
import appeng.api.networking.security.IActionSource;
import appeng.api.storage.MEStorage;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKeyTypes;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingOutputBuffer;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Items;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ReturnDeliveryTest {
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

    private final AEItemKey key = AEItemKey.of(Items.IRON_INGOT);
    private final StablePatternProviderLogic logic = mock(StablePatternProviderLogic.class);
    private final StablePatternProviderBlockEntity host = mock(StablePatternProviderBlockEntity.class);
    private final IEnergyService energy = mock(IEnergyService.class);
    private final UnlimitedPatternProviderReturnInventory inventory;
    private final InsertOnlyPatternProviderReturnInventory view;
    private final PendingOutputBuffer pending = new PendingOutputBuffer();

    ReturnDeliveryTest() {
        doCallRealMethod().when(logic).onReturnInventoryChanged();
        when(logic.getProviderHost()).thenReturn(host);
        var node = mock(IManagedGridNode.class);
        var grid = mock(IGrid.class);
        when(logic.getGridNode()).thenReturn(node);
        when(node.getGrid()).thenReturn(grid);
        when(grid.getEnergyService()).thenReturn(energy);
        try (var types = mockStatic(AEKeyTypes.class)) {
            types.when(AEKeyTypes::getAll).thenReturn(Set.of(key.getType()));
            inventory = UnlimitedPatternProviderReturnInventory.create(logic::onReturnInventoryChanged, null);
        }
        view = new InsertOnlyPatternProviderReturnInventory(inventory, logic);
        pending.enqueue(List.of(new GenericStack(key, 10)));
    }

    private void flush() {
        pending.deliver(stack -> view.insert(0, stack.what(), stack.amount(), Actionable.MODULATE));
    }

    @Test
    void networkCallbackCannotReinsertIntoAnUnsettledSlot() {
        var network = mock(MEStorage.class);
        var source = IActionSource.empty();
        when(energy.extractAEPower(anyDouble(), eq(Actionable.SIMULATE), any())).thenReturn(2D);
        inventory.setStack(0, new GenericStack(key, 10));
        when(network.insert(key, 10, Actionable.MODULATE, source)).thenAnswer(call -> {
            assertEquals(0, view.insert(0, key, 5, Actionable.MODULATE));
            assertFalse(view.canInsert());
            return 3L;
        });
        assertTrue(inventory.injectIntoNetwork(network, source, ignored -> {}));
        assertEquals(7, inventory.getAmount(0));
        assertTrue(view.canInsert());
        assertEquals(5, view.insert(0, key, 5, Actionable.MODULATE));
        assertEquals(12, inventory.getAmount(0));
        verify(energy).extractAEPower(2D, Actionable.MODULATE, PowerMultiplier.CONFIG);
    }

    @Test
    void energySimulationFailureDoesNotTouchTheReturnInventory() {
        when(energy.extractAEPower(anyDouble(), eq(Actionable.SIMULATE), any())).thenThrow(new IllegalStateException());
        flush();
        assertEquals(List.of(new GenericStack(key, 10)), pending.snapshot());
        assertTrue(inventory.isEmpty());
        verify(energy).extractAEPower(3D, Actionable.SIMULATE, PowerMultiplier.CONFIG);
        verify(energy, never()).extractAEPower(anyDouble(), eq(Actionable.MODULATE), any());
    }

    @Test
    void failedDebitDoesNotReplayAnAcceptedReturn() {
        when(energy.extractAEPower(anyDouble(), eq(Actionable.SIMULATE), any())).thenReturn(1D, 2D);
        when(energy.extractAEPower(anyDouble(), eq(Actionable.MODULATE), any())).thenThrow(new IllegalStateException());
        flush();
        assertEquals(4, inventory.getAmount(0));
        assertEquals(List.of(new GenericStack(key, 6)), pending.snapshot());
        flush();
        assertFalse(pending.hasPending());
        flush();
        assertEquals(10, inventory.getAmount(0));
        verify(energy).extractAEPower(1D, Actionable.MODULATE, PowerMultiplier.CONFIG);
        verify(energy).extractAEPower(2D, Actionable.MODULATE, PowerMultiplier.CONFIG);
    }

    @Test
    void hostNotificationsCannotInvalidateACommittedStack() {
        doThrow(new IllegalStateException()).when(logic).alertGridTick();
        doThrow(new IllegalStateException()).when(host).saveChanges();
        when(energy.extractAEPower(anyDouble(), eq(Actionable.SIMULATE), any())).thenReturn(3D);
        flush();
        flush();
        assertEquals(10, inventory.getAmount(0));
        assertFalse(pending.hasPending());
        verify(host).saveChanges();
        verify(energy).extractAEPower(3D, Actionable.MODULATE, PowerMultiplier.CONFIG);
    }

    @Test
    void fullStackAfterAnEmptySlotDoesNotCreateADuplicateKey() {
        int last = inventory.size() - 1;
        inventory.setStack(last, new GenericStack(key, Long.MAX_VALUE - 1));
        assertEquals(1, inventory.insert(0, key, 3, Actionable.SIMULATE));
        assertEquals(Long.MAX_VALUE - 1, inventory.getAmount(last));
        assertEquals(1, inventory.insert(0, key, 3, Actionable.MODULATE));
        assertEquals(0, inventory.insert(0, key, 3, Actionable.MODULATE));
        assertNull(inventory.getStack(0));
        var other = AEItemKey.of(Items.GOLD_INGOT);
        assertEquals(3, inventory.insert(0, other, 3, Actionable.MODULATE));
        assertEquals(other, inventory.getKey(0));
    }

    @Test
    void externalSimulationNeitherChargesNorInserts() {
        when(energy.extractAEPower(anyDouble(), eq(Actionable.SIMULATE), any())).thenReturn(1D);
        assertEquals(4, view.insert(0, key, 10, Actionable.SIMULATE));
        assertTrue(inventory.isEmpty());
        verify(energy, never()).extractAEPower(anyDouble(), eq(Actionable.MODULATE), any());
    }
}
