package com.moakiee.ae2lt.packaged.logic.multiblock;

import java.util.List;

import appeng.api.stacks.GenericStack;

public record VirtualCraftingResult(List<GenericStack> outputs, Commit commit) {

    /** Called once after lane admission. Failed charges can hand undelivered refunds to the provider. */
    @FunctionalInterface
    public interface Commit {
        boolean apply(java.util.function.Consumer<GenericStack> retainRefund);
    }

    public VirtualCraftingResult(List<GenericStack> outputs) {
        this(outputs, ignored -> true);
    }

    public VirtualCraftingResult {
        outputs = List.copyOf(outputs);
    }
}
