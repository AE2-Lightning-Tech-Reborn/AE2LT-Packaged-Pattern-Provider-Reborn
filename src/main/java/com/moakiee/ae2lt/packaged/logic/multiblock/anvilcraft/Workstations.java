package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import java.util.*;
import java.util.function.Predicate;
import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.*;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import com.moakiee.ae2lt.packaged.resource.ExperienceFluidPayment;
import com.moakiee.ae2lt.packaged.resource.ExperienceOrbPickupStrategy;
import dev.dubhe.anvilcraft.AnvilCraft;
import dev.dubhe.anvilcraft.init.recipe.ModRecipeTypes;
import dev.dubhe.anvilcraft.recipe.JewelCraftingRecipe;
import dev.dubhe.anvilcraft.util.anvil.AnvilMenuResult;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;

final class Workstations {
    private static final Set<String> TIERS = Set.of("royal", "ember", "frost", "transcendence");

    static boolean recognizes(String name) {
        if (name.equals("jewelcrafting_table")) return true;
        int separator = name.indexOf('_');
        return separator > 0 && TIERS.contains(name.substring(0, separator))
                && Set.of("smithing_table", "anvil", "grindstone").contains(name.substring(separator + 1));
    }

    static VirtualCraftingResult match(ServerLevel level, String name, Order order, IActionSource source) {
        var items = Order.items(order.inputs());
        if (items.isEmpty() || items.stream().anyMatch(stack -> !stack.isItemEnabled(level.enabledFeatures()))) return null;
        if (name.equals("jewelcrafting_table"))
            return order.fluids().isEmpty() ? jewel(level, order, items, source) : null;
        String tier = name.substring(0, name.indexOf('_'));
        if (name.endsWith("_smithing_table"))
            return order.fluids().isEmpty() ? Smithing.match(level, tier, order, items, source) : null;
        if (items.size() > 2 || items.stream().anyMatch(s -> s.getCount() > s.getMaxStackSize())) return null;
        var left = items.getFirst();
        var right = items.size() == 2 ? items.getLast() : ItemStack.EMPTY;
        if (name.endsWith("_anvil")) return anvil(tier, order, left, right, source);
        return Grinding.match(level, tier, order, left, right, source);
    }

    static boolean stocked(IActionSource source, Predicate<ItemStack> eligible) {
        if (source == null) return true; // Bind without depending on transient ME stock.
        var host = source.machine().orElse(null);
        var node = host == null ? null : host.getActionableNode();
        if (node == null) return false;
        var storage = node.getGrid().getStorageService().getInventory();
        for (var entry : storage.getAvailableStacks()) {
            if (entry.getLongValue() > 0 && entry.getKey() instanceof AEItemKey key && eligible.test(key.toStack())
                    && storage.extract(key, 1, Actionable.SIMULATE, source) == 1) return true;
        }
        return false;
    }

    private static VirtualCraftingResult jewel(ServerLevel level, Order order, List<ItemStack> items, IActionSource source) {
        for (var holder : level.getRecipeManager().getAllRecipesFor(ModRecipeTypes.JEWEL_CRAFTING_TYPE.get())) {
            var recipe = holder.value();
            var sample = recipe.result.getItem();
            if (order.outputs().stream().noneMatch(s -> s.what() instanceof AEItemKey key && key.getItem() == sample)) continue;
            long total = items.stream().mapToLong(ItemStack::getCount).sum();
            long extra = total - recipe.ingredients.size();
            if (extra < 0 || extra > 1) continue;
            var materials = new ArrayList<>(items);
            ItemStack original = ItemStack.EMPTY;
            if (extra == 1) {
                for (int i = 0; i < materials.size(); i++) {
                    var stack = materials.get(i);
                    if (!stack.is(sample)) continue;
                    original = stack.copyWithCount(1);
                    if (stack.getCount() == 1) materials.remove(i);
                    else materials.set(i, stack.copyWithCount(stack.getCount() - 1));
                    break;
                }
                if (original.isEmpty()) continue;
            }
            var input = new JewelCraftingRecipe.Input(original.isEmpty() ? sample.getDefaultInstance() : original, materials);
            if (recipe.ingredients.isEmpty() || !recipe.matches(input, level)) continue;
            var product = recipe.assemble(input, level.registryAccess());
            if (product.isEmpty() || !product.isItemEnabled(level.enabledFeatures())) continue;
            if (recipe.hasVanishingCurse) {
                var enchants = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
                enchants.set(level.registryAccess().holderOrThrow(Enchantments.VANISHING_CURSE), 1);
                product.set(DataComponents.ENCHANTMENTS, enchants.toImmutable());
            }
            if (order.produces(product, original) && (!original.isEmpty() || stocked(source, s -> s.is(sample))))
                return order.success();
        }
        return null;
    }

    private static VirtualCraftingResult anvil(String tier, Order order, ItemStack left, ItemStack right, IActionSource source) {
        var expected = Order.items(order.outputs());
        if (expected.size() != 1) return null;
        var customName = expected.getFirst().get(DataComponents.CUSTOM_NAME);
        String name = customName == null ? "" : customName.getString();
        if (name.length() > 50 || !name.equals(net.minecraft.util.StringUtil.filterText(name))) return null;
        var config = AnvilCraft.CONFIG.equipment;
        var builder = AnvilMenuResult.builder();
        switch (tier) {
            case "royal" -> builder.allowBeyondMaxLevel(config.royalAnvilBeyondMaxLevel);
            case "ember" -> builder.allowBeyondMaxLevel(config.emberAnvilBeyondMaxLevel).ignoreEnchantmentCompatible();
            case "frost" -> builder.allowBeyondMaxLevel(config.frostAnvilBeyondMaxLevel).allowUsingFrostMetalToRepair()
                    .noCostInRenaming().noTaxInRepairUsingItem().useNewRepairCostAlgorithm();
            case "transcendence" -> builder.allowBeyondMaxLevel(config.transcendenceAnvilBeyondMaxLevel)
                    .allowEnchantingMultipleItems().ignoreEnchantmentCompatible().noCostInRenaming()
                    .noTaxInRepairUsingItem().useNewRepairCostAlgorithm();
            default -> { return null; }
        }
        var result = builder.create();
        result.createResult(null, left.copy(), right.copy(), name, ignored -> true);
        if (result.result.isEmpty() || !order.produces(result.result)
                || result.repairItemCountCost > 0 && result.repairItemCountCost != right.getCount()) return null;
        return pay(order, result.xpCost, source);
    }

    static VirtualCraftingResult pay(Order order, int levels, IActionSource source) {
        long deficit = ExperienceCost.levels(levels);
        var outputs = new ArrayList<>(order.outputs());
        for (var fluid : order.fluids()) {
            if (!fluid.getFluid().is(ExperienceOrbPickupStrategy.EXPERIENCE)) return null;
            long used = Math.min(deficit, fluid.getAmount());
            deficit -= used;
            if (used < fluid.getAmount()) outputs.add(new GenericStack(AEFluidKey.of(fluid), fluid.getAmount() - used));
        }
        if (source == null || deficit == 0) return new VirtualCraftingResult(outputs);
        var payment = new ExperienceFluidPayment(source);
        long due = deficit;
        if (!payment.available(due)) return null;
        return new VirtualCraftingResult(order.outputs(), retain -> {
            try {
                if (payment.charge(due)) return true;
            } catch (RuntimeException failure) {
                payment.refund(retain);
                throw failure;
            }
            payment.refund(retain);
            return false;
        });
    }

    static ItemStack item(String path, int count) {
        return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("anvilcraft", path)), count);
    }
}
