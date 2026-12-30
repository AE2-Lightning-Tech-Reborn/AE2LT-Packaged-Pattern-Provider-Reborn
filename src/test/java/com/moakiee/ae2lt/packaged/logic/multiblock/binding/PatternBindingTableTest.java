package com.moakiee.ae2lt.packaged.logic.multiblock.binding;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PatternBindingTableTest {
    private record Pattern(int recipe) implements IPatternDetails {
        @Override public AEItemKey getDefinition() { throw new AssertionError(); }
        @Override public IInput[] getInputs() { return new IInput[0]; }
        @Override public List<GenericStack> getOutputs() { return List.of(); }
    }

    @Test void snapshotPreservesDistinctSlotsWithEqualPatterns() {
        var table = new PatternBindingTable();
        var first = new Pattern(1);
        var second = new Pattern(1);
        table.put(first, PatternBinding.unmatched(30));
        table.put(second, PatternBinding.unmatched(60));
        var snapshot = table.snapshot();
        assertEquals(2, snapshot.size());
        assertSame(table.get(first), snapshot.get(first));
        assertSame(table.get(second), snapshot.get(second));
        table.invalidate(first);
        assertNotNull(snapshot.get(first));
        snapshot.clear();
        assertNotNull(table.get(second));
    }
}
