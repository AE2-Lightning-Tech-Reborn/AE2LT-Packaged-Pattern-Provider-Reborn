package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import java.util.*;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.*;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import dev.dubhe.anvilcraft.init.item.ModComponents;
import dev.dubhe.anvilcraft.inventory.RoyalGrindstoneMenu;
import dev.dubhe.anvilcraft.util.CompatUtil;
import net.minecraft.core.component.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.*;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.item.*;
import net.minecraft.world.item.enchantment.*;
import net.neoforged.neoforge.capabilities.Capabilities;

final class Grinding {
    private static Set<DataComponentType<ItemEnchantments>> types() {
        var types = new LinkedHashSet<DataComponentType<ItemEnchantments>>();
        types.add(DataComponents.ENCHANTMENTS);
        types.add(DataComponents.STORED_ENCHANTMENTS);
        types.add(ModComponents.MERCILESS_ENCHANTMENTS);
        types.addAll(CompatUtil.ENCHANTMENTS_TYPES);
        return types;
    }

    static VirtualCraftingResult match(ServerLevel level, String tier, Order order, ItemStack tool, ItemStack modifier,
            IActionSource source) {
        boolean supreme = tier.equals("transcendence");
        if (tier.equals("royal") || supreme && (modifier.is(Items.GOLD_BLOCK) || modifier.is(Items.GOLD_INGOT)))
            return gold(order, tool, modifier, supreme);
        boolean transfer = !modifier.isEmpty();
        if (transfer && (modifier.getCount() != 1 || (!supreme && !(tier.equals("ember") && modifier.is(Items.BOOK)))
                || !validTarget(modifier))) return null;
        if (!transfer && !supreme && !tier.equals("frost")) return null;

        // Infer the selected entries from the returned source, then rebuild both outputs independently.
        for (var expected : Order.items(order.outputs())) {
            if (!expected.is(tool.getItem()) && !(tool.is(Items.ENCHANTED_BOOK) && expected.is(Items.BOOK))) continue;
            var remaining = tool.copy();
            var result = modifier.is(Items.BOOK) ? modifier.transmuteCopy(Items.ENCHANTED_BOOK) : modifier.copy();
            var target = result.is(Items.ENCHANTED_BOOK) ? DataComponents.STORED_ENCHANTMENTS : DataComponents.ENCHANTMENTS;
            var added = new ItemEnchantments.Mutable(result.getOrDefault(target, ItemEnchantments.EMPTY));
            long fee = tool.getOrDefault(DataComponents.REPAIR_COST, 0);
            int xp = 0;
            int selected = 0;
            for (var type : types()) {
                var before = tool.getOrDefault(type, ItemEnchantments.EMPTY);
                var after = expected.getOrDefault(type, ItemEnchantments.EMPTY);
                var kept = new ItemEnchantments.Mutable(before);
                for (var entry : before.entrySet()) {
                    var enchantment = entry.getKey();
                    if (enchantment.is(EnchantmentTags.CURSE) || after.getLevel(enchantment) != 0) continue;
                    selected++;
                    int rank = entry.getIntValue();
                    kept.removeIf(enchantment::equals);
                    added.set(enchantment, Math.max(rank, added.getLevel(enchantment)));
                    fee += (long) enchantment.value().getAnvilCost() * rank * tool.getCount();
                    xp = Math.addExact(xp, enchantment.value().getMinCost(rank));
                }
                if (!before.equals(kept.toImmutable())) remaining.set(type, kept.toImmutable());
            }
            if (selected == 0 || transfer && !supreme && selected != 1) continue;
            if ((supreme || !transfer) && remaining.is(Items.ENCHANTED_BOOK) && empty(remaining))
                remaining = remaining.transmuteCopy(Items.BOOK);
            if (transfer) {
                remaining.set(DataComponents.REPAIR_COST, AnvilMenu.calculateIncreasedRepairCost(
                        tool.getOrDefault(DataComponents.REPAIR_COST, 0)));
                if (!supreme) result = new ItemStack(Items.ENCHANTED_BOOK);
                result.set(target, added.toImmutable());
                if (order.produces(remaining, result))
                    return Workstations.pay(order, Math.clamp(fee, 0, Integer.MAX_VALUE), source);
            } else if (order.fluids().isEmpty() && order.produces(remaining)) {
                if (xp <= 0 || source == null) return order.success();
                var outputs = new ArrayList<>(order.outputs());
                long points = (long) xp + level.random.nextInt(xp);
                var fluid = net.minecraft.core.registries.BuiltInRegistries.FLUID.get(
                        net.minecraft.resources.ResourceLocation.parse("anvilcraft:exp_fluid"));
                outputs.add(new GenericStack(AEFluidKey.of(fluid), ExperienceCost.points(points)));
                return new VirtualCraftingResult(outputs);
            }
        }
        return null;
    }

    private static boolean validTarget(ItemStack stack) {
        if (stack.is(Items.BOOK) || stack.is(Items.ENCHANTED_BOOK)) return true;
        if (stack.getCapability(Capabilities.FluidHandler.ITEM) != null) return false;
        return stack.getItem().isEnchantable(stack) || stack.isDamageableItem() || stack.is(ItemTags.DURABILITY_ENCHANTABLE)
                || stack.is(ItemTags.MINING_ENCHANTABLE) || stack.is(ItemTags.WEAPON_ENCHANTABLE) || !empty(stack);
    }

    private static boolean empty(ItemStack stack) {
        return types().stream().allMatch(type -> stack.getOrDefault(type, ItemEnchantments.EMPTY).isEmpty());
    }

    private static VirtualCraftingResult gold(Order order, ItemStack tool, ItemStack gold, boolean supreme) {
        var recipe = RoyalGrindstoneMenu.REPAIR_COST_RECIPES.get(gold.getItem());
        if (recipe == null || !order.fluids().isEmpty() || tool.getCount() != 1) return null;
        var result = tool.copy();
        int penalty = tool.getOrDefault(DataComponents.REPAIR_COST, 0);
        int used = Math.min(penalty / recipe.count(), gold.getCount());
        result.set(DataComponents.REPAIR_COST, penalty - used * recipe.count());
        if (gold.is(Items.GOLD_INGOT)) {
            var types = supreme ? types() : Set.of(tool.is(Items.ENCHANTED_BOOK)
                    ? DataComponents.STORED_ENCHANTMENTS : DataComponents.ENCHANTMENTS);
            for (var type : types) {
                var before = tool.getOrDefault(type, ItemEnchantments.EMPTY);
                var next = new ItemEnchantments.Mutable(before);
                for (var key : before.keySet()) {
                    if (used + RoyalGrindstoneMenu.GOLD_PER_CURSE > gold.getCount()) break;
                    if (!key.is(EnchantmentTags.CURSE)) continue;
                    next.removeIf(key::equals);
                    used += RoyalGrindstoneMenu.GOLD_PER_CURSE;
                }
                if (!before.equals(next.toImmutable())) result.set(type, next.toImmutable());
            }
        }
        if (used != gold.getCount()) return null;
        if (result.is(Items.ENCHANTED_BOOK) && empty(result)) result = result.transmuteCopy(Items.BOOK);
        return order.produces(result, new ItemStack(recipe.item(), used)) ? order.success() : null;
    }
}
