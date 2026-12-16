package com.moakiee.ae2lt.packaged.mixin.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft.Structures;
import dev.anvilcraft.lib.v2.multiblock.dynamic.definition.MultiblockDefinition;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "dev.dubhe.anvilcraft.integration.jei.category.multiblock.MultiBlock4DCategory", remap = false)
abstract class AnvilCraftGiantCoreJeiMixin {
    // Placement rules skip the individual parts. Show one complete item in JEI and its pattern transfer.
    @WrapOperation(method = "setRecipe", require = 0, at = @At(value = "INVOKE",
            target = "Ldev/dubhe/anvilcraft/recipe/multiblock/MultiblockUtil;ingredientList("
                    + "Ldev/anvilcraft/lib/v2/multiblock/dynamic/definition/MultiblockDefinition;"
                    + "Lnet/minecraft/core/HolderLookup$Provider;)Ljava/util/List;"))
    private List<ItemStack> ae2ltpp$wholeCoreIngredient(MultiblockDefinition stage, HolderLookup.Provider registries,
            Operation<List<ItemStack>> original, @Local(argsOnly = true) RecipeHolder<?> recipe) {
        if (recipe.id().equals(Structures.GIANT_CORE_RECIPE)) {
            var whole = Structures.multipartIngredient(stage);
            if (whole.isPresent() && !(whole.get().getBlocks() instanceof HolderSet.Named<?>)) {
                return List.of(new ItemStack(whole.get().getBlocks().get(0).value()));
            }
        }
        return original.call(stage, registries);
    }
}
