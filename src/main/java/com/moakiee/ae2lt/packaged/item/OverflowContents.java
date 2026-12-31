package com.moakiee.ae2lt.packaged.item;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import com.mojang.serialization.Codec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.Item;

/** Immutable persisted payload held by an {@link OverflowParcelItem}. */
public record OverflowContents(List<GenericStack> stacks) {
    public static final OverflowContents EMPTY = new OverflowContents(List.of());

    public static final Codec<OverflowContents> CODEC =
            GenericStack.CODEC.listOf().xmap(OverflowContents::new, OverflowContents::stacks);

    public static final StreamCodec<RegistryFriendlyByteBuf, OverflowContents> STREAM_CODEC =
            GenericStack.STREAM_CODEC.apply(ByteBufCodecs.list())
                    .map(OverflowContents::new, OverflowContents::stacks);

    public OverflowContents {
        if (stacks == null || stacks.isEmpty()) {
            stacks = List.of();
        } else {
            var filtered = new ArrayList<GenericStack>(stacks.size());
            for (var stack : stacks) {
                if (stack != null && stack.amount() > 0) {
                    filtered.add(stack);
                }
            }
            stacks = filtered.isEmpty() ? List.of() : List.copyOf(filtered);
        }
    }

    public boolean isEmpty() {
        return stacks.isEmpty();
    }

    public BigInteger exactAmountOf(AEKey key) {
        if (key == null || stacks.isEmpty()) return BigInteger.ZERO;
        var total = BigInteger.ZERO;
        for (var stack : stacks) {
            if (key.equals(stack.what())) {
                total = total.add(BigInteger.valueOf(stack.amount()));
            }
        }
        return total;
    }

    public BigInteger exactAmountOfItem(Item item) {
        if (item == null || stacks.isEmpty()) return BigInteger.ZERO;
        var total = BigInteger.ZERO;
        for (var stack : stacks) {
            if (stack.what() instanceof AEItemKey itemKey && itemKey.getItem() == item) {
                total = total.add(BigInteger.valueOf(stack.amount()));
            }
        }
        return total;
    }

    /** Coalesce equal keys into Long.MAX_VALUE-bounded chunks without overflowing long. */
    public static List<GenericStack> coalesce(List<GenericStack> input) {
        if (input == null || input.isEmpty()) return List.of();
        var byKey = new LinkedHashMap<AEKey, BigInteger>();
        for (var stack : input) {
            if (stack == null || stack.amount() <= 0) continue;
            byKey.merge(stack.what(), BigInteger.valueOf(stack.amount()), BigInteger::add);
        }
        if (byKey.isEmpty()) return List.of();
        var maxLong = BigInteger.valueOf(Long.MAX_VALUE);
        var result = new ArrayList<GenericStack>(byKey.size());
        for (var entry : byKey.entrySet()) {
            var remaining = entry.getValue();
            while (remaining.compareTo(maxLong) > 0) {
                result.add(new GenericStack(entry.getKey(), Long.MAX_VALUE));
                remaining = remaining.subtract(maxLong);
            }
            if (remaining.signum() > 0) {
                result.add(new GenericStack(entry.getKey(), remaining.longValueExact()));
            }
        }
        return List.copyOf(result);
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof OverflowContents other && Objects.equals(stacks, other.stacks);
    }
}
