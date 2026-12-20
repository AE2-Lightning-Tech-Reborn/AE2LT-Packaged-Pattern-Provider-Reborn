package com.moakiee.ae2lt.packaged.patternprovider;

import org.jetbrains.annotations.Nullable;

import appeng.api.behaviors.GenericInternalInventory;
import appeng.api.config.Actionable;
import appeng.api.networking.IGrid;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.GenericStack;
import net.neoforged.neoforge.transfer.transaction.TransactionContext;

/**
 * Shared powered insertion for both the external capability and queued provider outputs.
 * This view accepts returns but never exposes stored contents.
 */
public final class InsertOnlyPatternProviderReturnInventory
        implements GenericInternalInventory {
    private final UnlimitedPatternProviderReturnInventory delegate;
    private final StablePatternProviderLogic logic;

    public InsertOnlyPatternProviderReturnInventory(
            UnlimitedPatternProviderReturnInventory delegate,
            StablePatternProviderLogic logic) {
        this.delegate = delegate;
        this.logic = logic;
    }

    @Override
    public int size() {
        return delegate.size();
    }

    @Override
    public @Nullable GenericStack getStack(int slot) {
        return null;
    }

    @Override
    public @Nullable AEKey getKey(int slot) {
        return null;
    }

    @Override
    public long getAmount(int slot) {
        return 0;
    }

    @Override
    public long getMaxAmount(AEKey key) {
        return Long.MAX_VALUE;
    }

    @Override
    public long getCapacity(AEKeyType space) {
        return Long.MAX_VALUE;
    }

    @Override
    public boolean canInsert() {
        return true;
    }

    @Override
    public boolean canExtract() {
        return false;
    }

    @Override
    public boolean isSupportedType(AEKeyType type) {
        return true;
    }

    @Override
    public boolean isAllowedIn(int slot, AEKey what) {
        return delegate.isAllowedIn(slot, what);
    }

    @Override
    public long insert(int slot, AEKey what, long amount, Actionable mode) {
        if (what == null || amount <= 0) {
            return 0;
        }
        IGrid grid;
        long affordable;
        try {
            grid = logic.getGridNode().getGrid();
            affordable = PatternProviderPowerCost.maxAffordable(grid, what, amount);
        } catch (RuntimeException | LinkageError failure) {
            // No inventory mutation has occurred. Leave all products with their current owner.
            appeng.core.AELog.warn("[ae2ltpp] Cannot simulate return energy, deferring delivery: %s", failure);
            return 0;
        }
        if (affordable <= 0) {
            return 0;
        }
        long inserted = delegate.insert(slot, what, affordable, mode);
        if (inserted > 0 && mode == Actionable.MODULATE) {
            try {
                PatternProviderPowerCost.consume(grid, what, inserted);
            } catch (RuntimeException | LinkageError failure) {
                // Return the receipt even if a debit failed after the insert. Otherwise the
                // pending buffer or an external machine could offer the same output again.
                appeng.core.AELog.warn("[ae2ltpp] Return energy debit unconfirmed for %d accepted units: %s",
                        inserted, failure);
            }
        }
        return inserted;
    }

    @Override
    public long extract(int slot, AEKey what, long amount, Actionable mode) {
        return 0;
    }

    @Override
    public void setStack(int slot, @Nullable GenericStack stack) {
        delegate.setStack(slot, stack);
    }

    @Override
    public void beginBatch() {
        delegate.beginBatch();
    }

    @Override
    public void endBatch() {
        delegate.endBatch();
    }

    @Override
    public void endBatchSuppressed() {
        delegate.endBatchSuppressed();
    }

    @Override
    public void onChange() {
        delegate.onChange();
    }

    @Override
    public void updateSnapshots(TransactionContext transaction) {
        delegate.updateSnapshots(transaction);
    }
}
