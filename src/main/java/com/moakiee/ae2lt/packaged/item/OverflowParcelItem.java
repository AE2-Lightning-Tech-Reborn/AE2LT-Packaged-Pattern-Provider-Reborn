package com.moakiee.ae2lt.packaged.item;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToLongFunction;

import appeng.api.config.Actionable;
import appeng.api.networking.IInWorldGridNodeHost;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic;
import com.moakiee.ae2lt.packaged.registry.PPDataComponents;
import com.moakiee.ae2lt.packaged.registry.PPItems;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

/**
 * Single-use recoverable container emitted when provider removal exceeds the safe loose-drop
 * stack budget. Every extracted unit is deducted immediately from the component; once empty
 * the parcel is consumed so its contents can never be reclaimed twice.
 */
public final class OverflowParcelItem extends Item {
    private static final int TOOLTIP_PREVIEW_LIMIT = 5;

    public OverflowParcelItem(Properties properties) {
        super(properties);
    }

    public static ItemStack create(List<GenericStack> stacks) {
        var coalesced = OverflowContents.coalesce(stacks);
        if (coalesced.isEmpty()) return ItemStack.EMPTY;
        var parcel = new ItemStack(PPItems.OVERFLOW_PARCEL.get());
        parcel.set(PPDataComponents.OVERFLOW_CONTENTS.get(), new OverflowContents(coalesced));
        return parcel;
    }

    public static OverflowContents contents(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof OverflowParcelItem)) {
            return OverflowContents.EMPTY;
        }
        var data = stack.get(PPDataComponents.OVERFLOW_CONTENTS.get());
        return data == null ? OverflowContents.EMPTY : data;
    }

    public static BigInteger storedAmountExact(ItemStack stack, AEKey key) {
        return contents(stack).exactAmountOf(key);
    }

    public static BigInteger storedItemAmountExact(ItemStack stack, Item item) {
        return contents(stack).exactAmountOfItem(item);
    }

    public static long storedItemAmount(List<ItemStack> stacks, Item item) {
        var total = BigInteger.ZERO;
        for (var stack : stacks) {
            total = total.add(storedItemAmountExact(stack, item));
        }
        return total.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) >= 0
                ? Long.MAX_VALUE : total.longValueExact();
    }

    /**
     * Transactional extraction into any receipt-returning sink. Deducts only confirmed
     * receipts and consumes the parcel item once no entries remain.
     */
    public static long extractInto(ItemStack parcel, ToLongFunction<GenericStack> sink) {
        if (parcel == null || parcel.isEmpty() || !(parcel.getItem() instanceof OverflowParcelItem)) {
            return 0;
        }
        var data = contents(parcel);
        if (data.isEmpty()) {
            consumeParcel(parcel);
            return 0;
        }
        var entries = data.stacks();
        var remaining = new ArrayList<GenericStack>(entries.size());
        long extractedTotal = 0;
        int index = 0;
        try {
            while (index < entries.size()) {
                var entry = entries.get(index);
                index++;
                long accepted = sink.applyAsLong(entry);
                if (accepted < 0 || accepted > entry.amount()) {
                    throw new IllegalStateException("Invalid parcel extraction receipt: "
                            + accepted + "/" + entry.amount());
                }
                if (accepted > 0) {
                    extractedTotal = extractedTotal > Long.MAX_VALUE - accepted
                            ? Long.MAX_VALUE : extractedTotal + accepted;
                }
                long left = entry.amount() - accepted;
                if (left > 0) {
                    remaining.add(new GenericStack(entry.what(), left));
                }
            }
        } finally {
            while (index < entries.size()) {
                remaining.add(entries.get(index++));
            }
            if (remaining.isEmpty()) {
                consumeParcel(parcel);
            } else {
                parcel.set(PPDataComponents.OVERFLOW_CONTENTS.get(), new OverflowContents(remaining));
            }
        }
        return extractedTotal;
    }

    /**
     * Transfers the entire parcel payload atomically into a packaged provider's owned recovery
     * buffer, consuming the parcel before notifying the provider so reentrancy cannot reclaim twice.
     */
    public static boolean extractIntoProvider(ItemStack parcel, PackagedPatternProviderLogic logic) {
        if (parcel == null || parcel.isEmpty() || !(parcel.getItem() instanceof OverflowParcelItem)) {
            return false;
        }
        var data = contents(parcel);
        if (data.isEmpty()) {
            consumeParcel(parcel);
            return false;
        }
        var stacks = data.stacks();
        consumeParcel(parcel);
        logic.recoverFromParcel(stacks);
        return true;
    }

    private static void consumeParcel(ItemStack parcel) {
        parcel.remove(PPDataComponents.OVERFLOW_CONTENTS.get());
        parcel.setCount(0);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        var level = context.getLevel();
        var stack = context.getItemInHand();
        if (contents(stack).isEmpty()) {
            if (!level.isClientSide()) consumeParcel(stack);
            return InteractionResult.PASS;
        }
        if (!(level instanceof ServerLevel serverLevel)) {
            return InteractionResult.SUCCESS;
        }
        var pos = context.getClickedPos();
        var be = serverLevel.getBlockEntity(pos);
        if (be instanceof PackagedPatternProviderBlockEntity provider
                && provider.getLogic() instanceof PackagedPatternProviderLogic logic) {
            return extractIntoProvider(stack, logic) ? InteractionResult.CONSUME : InteractionResult.PASS;
        }
        if (be instanceof IInWorldGridNodeHost host) {
            var node = host.getGridNode(context.getClickedFace());
            if (node == null) node = host.getGridNode(null);
            var grid = node != null && node.isActive() ? node.getGrid() : null;
            if (grid != null) {
                var storage = grid.getStorageService().getInventory();
                var source = context.getPlayer() != null
                        ? IActionSource.ofPlayer(context.getPlayer()) : IActionSource.empty();
                long moved = extractInto(stack, entry ->
                        storage.insert(entry.what(), entry.amount(), Actionable.MODULATE, source));
                if (moved > 0) return InteractionResult.CONSUME;
            }
        }
        var handler = serverLevel.getCapability(Capabilities.ItemHandler.BLOCK, pos, context.getClickedFace());
        if (handler == null) {
            handler = serverLevel.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
        }
        if (handler != null) {
            var target = handler;
            long moved = extractInto(stack, entry -> insertIntoItemHandler(target, entry));
            if (moved > 0) return InteractionResult.CONSUME;
        }
        return InteractionResult.PASS;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        var stack = player.getItemInHand(hand);
        if (contents(stack).isEmpty()) {
            if (!level.isClientSide()) consumeParcel(stack);
            return InteractionResultHolder.pass(stack);
        }
        if (level.isClientSide()) {
            return InteractionResultHolder.success(stack);
        }
        long moved = extractInto(stack, entry -> insertIntoPlayerInventory(player.getInventory(), entry));
        return moved > 0 ? InteractionResultHolder.consume(stack) : InteractionResultHolder.pass(stack);
    }

    private static long insertIntoItemHandler(IItemHandler handler, GenericStack entry) {
        if (!(entry.what() instanceof AEItemKey itemKey)) return 0;
        long remaining = entry.amount();
        long accepted = 0;
        int maxStack = Math.max(1, itemKey.getMaxStackSize());
        while (remaining > 0) {
            int count = (int) Math.min(remaining, maxStack);
            var leftover = ItemHandlerHelper.insertItemStacked(handler, itemKey.toStack(count), false);
            int inserted = count - leftover.getCount();
            if (inserted <= 0) break;
            accepted += inserted;
            remaining -= inserted;
        }
        return accepted;
    }

    private static long insertIntoPlayerInventory(Inventory inventory, GenericStack entry) {
        if (!(entry.what() instanceof AEItemKey itemKey)) return 0;
        long remaining = entry.amount();
        long accepted = 0;
        int maxStack = Math.max(1, itemKey.getMaxStackSize());
        while (remaining > 0) {
            int count = (int) Math.min(remaining, maxStack);
            var candidate = itemKey.toStack(count);
            inventory.add(candidate);
            int inserted = count - candidate.getCount();
            if (inserted <= 0) break;
            accepted += inserted;
            remaining -= inserted;
        }
        return accepted;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context,
                                List<Component> tooltip, TooltipFlag flag) {
        super.appendHoverText(stack, context, tooltip, flag);
        var data = contents(stack);
        if (data.isEmpty()) return;
        tooltip.add(Component.translatable("tooltip.ae2ltpp.overflow_parcel.hint")
                .withStyle(ChatFormatting.GRAY));
        int shown = Math.min(TOOLTIP_PREVIEW_LIMIT, data.stacks().size());
        for (int i = 0; i < shown; i++) {
            var entry = data.stacks().get(i);
            tooltip.add(Component.literal(" - ")
                    .append(entry.what().getDisplayName())
                    .append(" x " + entry.amount())
                    .withStyle(ChatFormatting.YELLOW));
        }
        int extra = data.stacks().size() - shown;
        if (extra > 0) {
            tooltip.add(Component.translatable("tooltip.ae2ltpp.overflow_parcel.more", extra)
                    .withStyle(ChatFormatting.DARK_GRAY));
        }
    }
}
