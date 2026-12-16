package com.moakiee.ae2lt.packaged.mixin;

import com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft.Structures;
import dev.anvilcraft.lib.v2.multiblock.dynamic.definition.MultiblockDefinition;
import dev.dubhe.anvilcraft.block.AccelerationRingBlock;
import dev.dubhe.anvilcraft.block.GiantAnvilBlock;
import dev.dubhe.anvilcraft.block.entity.SpacetimeSupercomputerBlockEntity;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockInput;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "dev.dubhe.anvilcraft.recipe.multiblock.MultiblockUtil", remap = false)
abstract class AnvilCraftCoreStructureMixin {
    // Native corner-first removal breaks the center by neighbor updates, dropping the ingredient
    // outside the computer. Capture the actual main part first, only for our two full-cube stages.
    @Inject(method = "consume", at = @At("HEAD"), cancellable = true, require = 0)
    private static void ae2ltpp$consumeCoreStructure(Level level, MultiblockDefinition definition,
            MultiblockInput input, BlockPos corner, Rotation rotation, CallbackInfoReturnable<List<ItemStack>> cir) {
        if (!(level instanceof ServerLevel server) || input.size() != 3
                || !(level.getBlockEntity(input.centerPos()) instanceof SpacetimeSupercomputerBlockEntity computer)) return;
        var recipe = computer.getProcessingRecipe();
        if (recipe == null || !recipe.id().equals(Structures.GIANT_CORE_RECIPE)
                || definition.definition().size() != 27) return;
        int step = computer.getProcessingStep();
        var middle = corner.offset(1, 1, 1);
        var state = level.getBlockState(middle);
        if (!(step == 1 && state.getBlock() instanceof GiantAnvilBlock
                || step == 2 && state.getBlock() instanceof AccelerationRingBlock)) return;
        var block = (dev.dubhe.anvilcraft.block.multipart.AbstractMultiPartBlock<?>) state.getBlock();
        var end = corner.offset(2, 2, 2);
        for (var pos : BlockPos.betweenClosed(corner, end)) {
            var part = level.getBlockState(pos);
            if (!part.is(block) || !block.getMainPartPos(pos, part).equals(middle)) return;
        }
        var drops = Block.getDrops(state, server, middle, level.getBlockEntity(middle));
        // Removing the center directly allows the remaining non-dropping parts to disassemble.
        level.setBlockAndUpdate(middle, Blocks.AIR.defaultBlockState());
        for (var pos : BlockPos.betweenClosed(corner, end)) {
            if (level.getBlockState(pos).is(block)) level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        }
        cir.setReturnValue(drops);
    }
}
