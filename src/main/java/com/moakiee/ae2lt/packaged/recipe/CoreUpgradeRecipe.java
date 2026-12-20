package com.moakiee.ae2lt.packaged.recipe;

import java.util.List;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;

import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.KeyCounter;

import com.moakiee.ae2lt.packaged.item.MultiblockAdapterItem;
import com.moakiee.ae2lt.packaged.logic.multiblock.shared.IngredientAssignment;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/** The installed core is a completion requirement, never a transported pattern input. */
public record CoreUpgradeRecipe(List<Ingredient> materials, ItemStackTemplate requiredCore, ItemStackTemplate result)
        implements Recipe<CraftingInput> {
    public static final MapCodec<CoreUpgradeRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            Ingredient.CODEC.listOf(1, 81).fieldOf("ingredients").forGetter(CoreUpgradeRecipe::materials),
            ItemStackTemplate.CODEC.fieldOf("required_core").forGetter(CoreUpgradeRecipe::requiredCore),
            ItemStackTemplate.CODEC.fieldOf("result").forGetter(CoreUpgradeRecipe::result)
    ).apply(instance, CoreUpgradeRecipe::new));

    public enum Mode {
        INSTALLED, SUPPLIED
    }

    @org.jetbrains.annotations.Nullable
    public Mode completionMode(ItemStack installed, IPatternDetails pattern, KeyCounter[] inputs) {
        if (requiredCore.count() != 1 || result.count() != 1
                || !(requiredCore.item().value() instanceof MultiblockAdapterItem previous)
                || !(result.item().value() instanceof MultiblockAdapterItem next)
                || previous == next || !next.coveredAdapterIds().containsAll(previous.coveredAdapterIds())
                || pattern.getOutputs().size() != 1 || pattern.getPrimaryOutput().amount() != 1
                || !AEItemKey.of(result.create()).equals(pattern.getPrimaryOutput().what())) {
            return null;
        }

        var supplied = new java.util.ArrayList<IngredientAssignment.Input<AEItemKey>>();
        var oldKey = AEItemKey.of(requiredCore.create());
        boolean suppliedCore = false;
        for (var counter : inputs) {
            for (var entry : counter) {
                if (!(entry.getKey() instanceof AEItemKey key) || entry.getLongValue() <= 0) {
                    return null;
                }
                if (oldKey.equals(key)) {
                    suppliedCore = true;
                    if (entry.getLongValue() != 1) {
                        return null;
                    }
                } else {
                    supplied.add(new IngredientAssignment.Input<>(key, entry.getLongValue()));
                }
            }
        }
        if (!suppliedCore && (installed.getCount() != 1 || !oldKey.equals(AEItemKey.of(installed)))) {
            return null;
        }
        var assignment = IngredientAssignment.assign(materials, supplied, 1, (ingredient, key) -> ingredient.test(key.toStack()));
        if (assignment == null) {
            return null;
        }
        return suppliedCore ? Mode.SUPPLIED : Mode.INSTALLED;
    }

    @Override
    public boolean matches(CraftingInput input, Level level) {
        return false;
    }

    @Override
    public ItemStack assemble(CraftingInput input) {
        return result.create();
    }

    @Override
    public RecipeSerializer<CoreUpgradeRecipe> getSerializer() {
        return CoreUpgradeRecipes.SERIALIZER.get();
    }

    @Override
    public RecipeType<CoreUpgradeRecipe> getType() {
        return CoreUpgradeRecipes.TYPE.get();
    }

    @Override
    public boolean isSpecial() {
        return true;
    }

    @Override
    public boolean showNotification() {
        return false;
    }

    @Override
    public String group() {
        return "";
    }

    @Override
    public PlacementInfo placementInfo() {
        return PlacementInfo.NOT_PLACEABLE;
    }

    @Override
    public RecipeBookCategory recipeBookCategory() {
        return RecipeBookCategories.CRAFTING_MISC;
    }
}
