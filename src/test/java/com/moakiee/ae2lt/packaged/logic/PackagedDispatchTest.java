package com.moakiee.ae2lt.packaged.logic;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;

import appeng.api.config.Actionable;
import appeng.api.config.PowerMultiplier;
import appeng.api.networking.IGrid;
import appeng.api.networking.energy.IEnergyService;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

class PackagedDispatchTest {
    @Test
    void blockedRetriesDoNotDirtyTheHostButPartialAndUncertainReceiptsDo() {
        var inputs = new PendingBatchInputs();
        var id = ResourceLocation.parse("test:port");
        var port = new PendingBatchInputs.Delivery(id, id, BlockPos.ZERO, Direction.UP, id,
                new GenericStack(mock(AEKey.class), 10));
        inputs.adopt(List.of(port, port.withAmount(5)));
        for (int tick = 0; tick < 100; tick++) {
            assertFalse(PackagedPatternProviderLogic.retryInputs(inputs, d -> 0));
        }
        assertTrue(PackagedPatternProviderLogic.retryInputs(inputs, d -> d == port ? 3 : 0));
        assertEquals(List.of(port.withAmount(7), port.withAmount(5)), inputs.snapshot());
        assertTrue(PackagedPatternProviderLogic.retryInputs(inputs, d -> { throw new IllegalStateException(); }));
        assertEquals(List.of(port.withAmount(5)), inputs.snapshot());
        assertTrue(PackagedPatternProviderLogic.retryInputs(inputs, d -> d.stack().amount()));
        assertFalse(inputs.hasPending());
    }

    @Test
    void virtualBatchUsesOneSizingProbeAndNeverTruncatesLongLimits() {
        var grid = mock(IGrid.class);
        var energy = mock(IEnergyService.class);
        when(grid.getEnergyService()).thenReturn(energy);
        when(energy.getIdlePowerUsage()).thenReturn(0.25);
        when(energy.extractAEPower(anyDouble(), eq(Actionable.SIMULATE), eq(PowerMultiplier.CONFIG)))
                .thenReturn(21.25);
        assertEquals(7, VirtualLaneDispatch.affordableVirtualCopies(grid, 3, 64));
        verify(energy, times(1)).extractAEPower(192.25, Actionable.SIMULATE, PowerMultiplier.CONFIG);
        verify(energy, times(1)).extractAEPower(anyDouble(), any(), any());
        assertEquals(7, VirtualLaneDispatch.affordableVirtualCopies(grid, 3, Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE,
                VirtualLaneDispatch.affordableVirtualCopies(null, 0, Long.MAX_VALUE));
        verify(energy, never()).extractAEPower(anyDouble(), eq(Actionable.MODULATE), any());
    }
}
