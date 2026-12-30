package com.moakiee.ae2lt.packaged.patternprovider;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.AEKeyType;
import appeng.api.stacks.GenericStack;
import appeng.api.storage.AEKeySlotFilter;
import appeng.helpers.patternprovider.PatternProviderReturnInventory;
import org.jetbrains.annotations.Nullable;

/**
 * Insert-only return inventory with unlimited amount per occupied key slot.
 */
public final class UnlimitedPatternProviderReturnInventory
        extends PatternProviderReturnInventory {

    private UnlimitedPatternProviderReturnInventory(Runnable listener) {
        super(listener);
    }

    static UnlimitedPatternProviderReturnInventory create(
            Runnable listener, @Nullable AEKeySlotFilter filter) {
        var inventory = new UnlimitedPatternProviderReturnInventory(listener);
        if (filter != null) {
            inventory.setFilter(filter);
        }
        return inventory;
    }

    @Override
    public long insert(int slot, AEKey what, long amount, Actionable mode) {
        // AE2 writes the remaining quantity after the network callback. Reject
        // reentrant inserts until that receipt has been settled.
        if (what == null || amount <= 0 || !canInsert() || !isAllowedIn(slot, what)) {
            return 0;
        }
        // A hole before an existing key is only a fallback, even if that key is saturated.
        int firstEmpty = -1;
        for (int i = 0; i < size(); i++) {
            var key = getKey(i);
            if (key == null) {
                if (firstEmpty < 0) firstEmpty = i;
            } else if (what.equals(key)) {
                long stored = getAmount(i);
                long accepted = Math.min(amount, Long.MAX_VALUE - stored);
                if (accepted > 0 && mode == Actionable.MODULATE) {
                    setStack(i, new GenericStack(what, stored + accepted));
                }
                return accepted;
            }
        }
        if (firstEmpty < 0) return 0;
        if (mode == Actionable.MODULATE) {
            setStack(firstEmpty, new GenericStack(what, amount));
        }
        return amount;
    }

    @Override
    public long extract(int slot, AEKey what, long amount, Actionable mode) {
        return 0;
    }

    @Override
    public boolean canExtract() {
        return false;
    }

    @Override
    public long getMaxAmount(AEKey key) {
        return Long.MAX_VALUE;
    }

    @Override
    public long getCapacity(AEKeyType space) {
        return Long.MAX_VALUE;
    }
}
