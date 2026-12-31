package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import java.util.*;
import appeng.api.networking.security.IActionSource;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import com.moakiee.ae2lt.packaged.recipe.RoyalSmithingRecipe;
import dev.dubhe.anvilcraft.init.item.ModItemTags;
import dev.dubhe.anvilcraft.init.recipe.ModRecipeTypes;
import dev.dubhe.anvilcraft.item.template.mto.BaseMultipleToOneTemplateItem;
import dev.dubhe.anvilcraft.recipe.frost.*;
import dev.dubhe.anvilcraft.recipe.multiple.MultipleToOneSmithingRecipeInput;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;

final class Smithing {
    static VirtualCraftingResult match(ServerLevel level, String tier, Order order, List<ItemStack> items, IActionSource source) {
        // A borrowed template is the first input and has to appear unchanged among the outputs.
        if (items.size() > 1 && items.getFirst().getCount() == 1 && order.outputs().contains(Order.item(items.getFirst()))
                && assemble(level, tier, order, items.subList(1, items.size()), items.getFirst(), true))
            return order.success();
        if (order.outputs().size() != 1) return null;
        if (tier.equals("transcendence") || source == null) {
            for (Item item : BuiltInRegistries.ITEM) {
                if (!(item instanceof SmithingTemplateItem) && !item.builtInRegistryHolder().is(ModItemTags.TEMPLATES)) continue;
                if (assemble(level, tier, order, items, item.getDefaultInstance(), false)) return order.success();
            }
        }
        if (source != null && Workstations.stocked(source, template -> assemble(level, tier, order, items, template, false)))
            return order.success();
        return null;
    }

    private static boolean assemble(ServerLevel level, String tier, Order order, List<ItemStack> inputs,
            ItemStack template, boolean borrowed) {
        if (inputs.isEmpty() || !template.isItemEnabled(level.enabledFeatures())) return false;
        ItemStack returned = borrowed ? template : ItemStack.EMPTY;
        boolean all = tier.equals("transcendence");
        var manager = level.getRecipeManager();
        if ((all || tier.equals("royal")) && inputs.size() == 2
                && inputs.getFirst().getCount() == 1 && inputs.getLast().getCount() == 1) {
            var input = new SmithingRecipeInput(template, inputs.getFirst(), inputs.getLast());
            var ordinary = manager.getRecipesFor(RecipeType.SMITHING, input, level);
            for (var recipe : RoyalSmithingRecipe.matches(level, input, ordinary)) {
                var result = recipe.value().assemble(input, level.registryAccess());
                if (!result.isEmpty() && result.isItemEnabled(level.enabledFeatures()) && order.produces(result, returned)) return true;
            }
        }
        if ((all || tier.equals("ember")) && template.getItem() instanceof BaseMultipleToOneTemplateItem mold
                && inputs.getFirst().getCount() == 1) {
            var slots = new ArrayList<ItemStack>();
            // AE may merge repeated keys. Re-expand the ordered input slots before applying modifiers.
            for (int i = 1; i < inputs.size(); i++) {
                var stack = inputs.get(i);
                if (stack.getCount() > mold.getSize() - slots.size()) return false;
                for (int n = 0; n < stack.getCount(); n++) slots.add(stack.copyWithCount(1));
            }
            if (slots.size() != mold.getSize()) return false;
            var input = new MultipleToOneSmithingRecipeInput(template, inputs.getFirst(), slots);
            for (var recipe : manager.getRecipesFor(ModRecipeTypes.MULTIPLE_TO_ONE_SMITHING_TYPE.get(), input, level)) {
                var result = recipe.value().assemble(input, level);
                if (!result.isEmpty() && result.isItemEnabled(level.enabledFeatures()) && order.produces(result, returned)) return true;
            }
        }
        if ((all || tier.equals("frost")) && inputs.size() <= 2 && inputs.getFirst().getCount() == 1
                && inputs.getLast().getCount() <= inputs.getLast().getMaxStackSize()) {
            var input = new FrostSmithingRecipeInput(template, inputs.getFirst(),
                    inputs.size() == 2 ? inputs.getLast() : ItemStack.EMPTY);
            var recipes = new ArrayList<IFrostSmithingRecipe>();
            manager.getRecipesFor(ModRecipeTypes.PERMUTATION_TYPE.get(), input, level).forEach(r -> recipes.add(r.value()));
            manager.getRecipesFor(ModRecipeTypes.DEFORMATION_TYPE.get(), input, level).forEach(r -> recipes.add(r.value()));
            for (var recipe : recipes) {
                var options = recipe.options(input);
                for (int i = 0; i < options.size(); i++) {
                    if (options.get(i).cost(recipe, input) != input.material().getCount()) continue;
                    var result = recipe.assemble(i, input, level);
                    if (!result.isEmpty() && result.isItemEnabled(level.enabledFeatures()) && order.produces(result, returned)) return true;
                }
            }
        }
        return false;
    }
}
