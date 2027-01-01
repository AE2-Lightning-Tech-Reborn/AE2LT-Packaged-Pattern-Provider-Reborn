package com.moakiee.ae2lt.packaged.mixin.client;

import appeng.api.stacks.GenericStack;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.moakiee.ae2lt.packaged.client.jei.PackagedCoreJeiPlugin;
import com.moakiee.ae2lt.packaged.logic.multiblock.occultism.OccultismRitualOutputs;
import java.util.List;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** Adjust processing outputs only, leaving the JEI layout, input choices and recipe lookup intact. */
@Pseudo
@Mixin(targets = "tamaized.ae2jeiintegration.integration.modules.jei.transfer.EncodePatternTransferHandler", remap = false)
public abstract class OccultismPatternTransferMixin {
    @ModifyExpressionValue(method = "transferRecipe", at = @At(value = "INVOKE",
            target = "Ltamaized/ae2jeiintegration/integration/modules/jei/GenericEntryStackHelper;"
                    + "ofOutputs(Lmezz/jei/api/gui/ingredient/IRecipeSlotsView;)Ljava/util/List;"), require = 0)
    private List<GenericStack> ae2ltpp$ritualOutputs(
            List<GenericStack> outputs,
            @Local(argsOnly = true) Object recipe
    ) {
        var nativeRecipe = recipe instanceof PackagedCoreJeiPlugin.CoreRecipe core ? core.nativeRecipe() : recipe;
        if (nativeRecipe instanceof RecipeHolder<?> holder) {
            return OccultismRitualOutputs.forPattern(holder.value(), outputs);
        }
        return outputs;
    }
}
