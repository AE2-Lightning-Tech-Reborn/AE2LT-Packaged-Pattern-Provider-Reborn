package com.moakiee.ae2lt.packaged.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.item.OverflowContents;
import com.moakiee.ae2lt.packaged.item.OverflowParcelItem;
import net.minecraft.world.item.ItemStack;

/**
 * Conserves arbitrary quantities during provider removal without spawning unbounded world
 * entities or triggering AE2's 1,000-stack drop truncation.
 */
public final class RemovalDropSettlement {
    /** Loose stacks emitted directly before overflowing remaining quantities into recoverable parcels. */
    public static final int MAX_LOOSE_STACKS = 64;
    /** Maximum distinct generic entries packed into a single parcel item. */
    public static final int MAX_ENTRIES_PER_PARCEL = 256;

    private RemovalDropSettlement() {}

    public static void addBoundedDrops(List<GenericStack> stacks, List<ItemStack> drops) {
        addBoundedDrops(stacks, drops, OverflowParcelItem::create);
    }

    static void addBoundedDrops(List<GenericStack> stacks, List<ItemStack> drops,
                                Function<List<GenericStack>, ItemStack> parcelFactory) {
        if (stacks == null || stacks.isEmpty()) return;
        int looseRemaining = MAX_LOOSE_STACKS;
        var parcelEntries = new ArrayList<GenericStack>();

        for (var stack : stacks) {
            if (stack == null || stack.amount() <= 0) continue;
            long remaining = stack.amount();
            if (stack.what() instanceof AEItemKey itemKey && looseRemaining > 0) {
                int maxStackSize = Math.max(1, itemKey.getMaxStackSize());
                while (remaining > 0 && looseRemaining > 0) {
                    int count = (int) Math.min(remaining, maxStackSize);
                    drops.add(itemKey.toStack(count));
                    remaining -= count;
                    looseRemaining--;
                }
            }
            if (remaining > 0) {
                parcelEntries.add(new GenericStack(stack.what(), remaining));
            }
        }

        if (parcelEntries.isEmpty()) return;
        var coalesced = OverflowContents.coalesce(parcelEntries);
        for (int start = 0; start < coalesced.size(); start += MAX_ENTRIES_PER_PARCEL) {
            int end = Math.min(coalesced.size(), start + MAX_ENTRIES_PER_PARCEL);
            var parcel = parcelFactory.apply(coalesced.subList(start, end));
            if (parcel != null && !parcel.isEmpty()) {
                drops.add(parcel);
            }
        }
    }
}
