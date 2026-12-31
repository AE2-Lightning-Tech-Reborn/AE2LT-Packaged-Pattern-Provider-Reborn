package com.moakiee.ae2lt.packaged.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.moakiee.ae2lt.packaged.recipe.RoyalSmithingRecipe;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = {
        "dev.dubhe.anvilcraft.inventory.RoyalSmithingMenu",
        "dev.dubhe.anvilcraft.inventory.TranscendenceSmithingMenu"
}, remap = false)
abstract class AnvilCraftSmithingMixin {
    // Both menus cache eligible ingredients at construction, separately from result lookup.
    @WrapOperation(method = "<init>(Lnet/minecraft/world/inventory/MenuType;ILnet/minecraft/world/entity/player/Inventory;"
            + "Lnet/minecraft/world/inventory/ContainerLevelAccess;)V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/crafting/RecipeManager;getAllRecipesFor(Lnet/minecraft/world/item/crafting/RecipeType;)Ljava/util/List;"))
    private List<RecipeHolder<SmithingRecipe>> ae2ltpp$includeRoyalIngredients(RecipeManager manager,
            RecipeType<?> type, Operation<List<RecipeHolder<SmithingRecipe>>> original) {
        var recipes = original.call(manager, type);
        if (type != RecipeType.SMITHING) return recipes;
        return Stream.concat(recipes.stream(), manager.getAllRecipesFor(RoyalSmithingRecipe.TYPE).stream()).toList();
    }

    @WrapOperation(method = {"createResult()V", "createRoyalResult()V"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/crafting/RecipeManager;getRecipesFor(Lnet/minecraft/world/item/crafting/RecipeType;Lnet/minecraft/world/item/crafting/RecipeInput;Lnet/minecraft/world/level/Level;)Ljava/util/List;"))
    private List<RecipeHolder<SmithingRecipe>> ae2ltpp$matchRoyalUpgrade(RecipeManager manager,
            RecipeType<?> type, RecipeInput input, Level level, Operation<List<RecipeHolder<SmithingRecipe>>> original) {
        var recipes = original.call(manager, type, input, level);
        if (type != RecipeType.SMITHING || !(input instanceof SmithingRecipeInput smithing)) return recipes;
        return RoyalSmithingRecipe.matches(level, smithing, recipes);
    }
}
