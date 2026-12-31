package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import java.util.*;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.*;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import dev.dubhe.anvilcraft.api.recipe.CauldronProcessing;
import dev.dubhe.anvilcraft.block.LargeCauldronBlock;
import dev.dubhe.anvilcraft.block.entity.LargeCauldronBlockEntity;
import dev.dubhe.anvilcraft.init.recipe.ModRecipeTypes;
import dev.dubhe.anvilcraft.recipe.anvil.wrap.*;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.fluids.FluidStack;

record Cauldrons(ServerLevel level, BlockPos center, boolean large, boolean ignited, int tanks, int capacity) {
    static Cauldrons resolve(ServerLevel level, BlockPos pos, String name) {
        if (!name.equals("large_cauldron")) return new Cauldrons(level, pos, false, name.equals("fire_cauldron"), 1, 1000);
        var state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof LargeCauldronBlock block)) return null;
        var center = block.getMainPartPos(pos, state);
        if (!level.isLoaded(center) || !(level.getBlockEntity(center) instanceof LargeCauldronBlockEntity main)
                || !main.isMainPart()) return null;
        for (var part : BlockPos.betweenClosed(center.offset(-1, -1, -1), center.offset(1, 1, 1))) {
            if (!level.isLoaded(part)) return null;
            var current = level.getBlockState(part);
            if (!current.is(block) || !center.equals(block.getMainPartPos(part, current))) return null;
        }
        return new Cauldrons(level, center, true, main.isIgnited(), main.getFluids().getTanks(),
                main.getFluids().getTankCapacity(0));
    }

    private boolean helper(ResourceLocation category) {
        if (category == null) return true;
        int radius = large ? 1 : 0;
        var base = center.below(radius + 1);
        for (var pos : BlockPos.betweenClosed(base.offset(-radius, 0, -radius), base.offset(radius, 0, radius))) {
            if (level.isLoaded(pos) && CauldronProcessing.matches(category, level.getBlockState(pos))) return true;
        }
        return false;
    }

    private boolean fits(List<GenericStack> stacks) {
        int used = 0;
        for (var entry : Order.totals(stacks).entrySet()) {
            if (entry.getKey() instanceof AEFluidKey && (++used > tanks || entry.getValue() > capacity)) return false;
        }
        return true;
    }

    static VirtualCraftingResult match(ServerLevel level, BlockPos pos, String name, Order order,
            List<ItemStack> items, IActionSource source) {
        var pot = resolve(level, pos, name);
        if (pot == null || !pot.fits(order.inputs()) || !pot.fits(order.outputs())) return null;
        var fluids = order.fluids();
        var manager = level.getRecipeManager();
        if (pot.large && items.isEmpty()) {
            for (var holder : manager.getAllRecipesFor(ModRecipeTypes.FLUID_MIXING_TYPE.get())) {
                var recipe = holder.value();
                int batches = recipe.getMaximumBatches(fluids);
                if (batches <= 0 || recipe.consume(fluids, batches).filter(rest -> rest.stream().allMatch(FluidStack::isEmpty)).isEmpty()) continue;
                var products = new ArrayList<GenericStack>();
                var liquid = recipe.getFluidResults(batches);
                if (liquid.isEmpty()) continue;
                for (var stack : liquid.get()) products.add(Order.fluid(stack));
                for (var stack : recipe.getItemResults()) products.add(new GenericStack(AEItemKey.of(stack),
                        Math.multiplyExact((long) batches, stack.getCount())));
                if (Order.totals(products).equals(Order.totals(order.outputs()))) return order.success();
            }
        }
        if (fluids.size() > 1) return null;
        var fluid = fluids.isEmpty() ? FluidStack.EMPTY : fluids.getFirst();
        var types = List.of(ModRecipeTypes.ITEM_COMPRESS_TYPE.get(), ModRecipeTypes.SOLID_LIQUID_TYPE.get(),
                ModRecipeTypes.FAST_COOKING_TYPE.get(), ModRecipeTypes.SUPER_HEATING_TYPE.get(),
                ModRecipeTypes.TIME_WARP_TYPE.get(), ModRecipeTypes.NEUTRON_IRRADIATION_TYPE.get(),
                ModRecipeTypes.SQUEEZING_TYPE.get());
        for (var type : types) {
            if (pot.large && type == ModRecipeTypes.SQUEEZING_TYPE.get()) continue;
            ResourceLocation category = type == ModRecipeTypes.FAST_COOKING_TYPE.get() ? CauldronProcessing.FAST_COOKING
                    : type == ModRecipeTypes.SUPER_HEATING_TYPE.get() ? CauldronProcessing.SUPER_HEATING
                    : type == ModRecipeTypes.TIME_WARP_TYPE.get() ? CauldronProcessing.TIME_WARP
                    : type == ModRecipeTypes.NEUTRON_IRRADIATION_TYPE.get() ? CauldronProcessing.NEUTRON_IRRADIATION : null;
            if (!pot.helper(category)) continue;
            for (var holder : manager.getAllRecipesFor(type)) {
                AbstractProcessRecipe<?> recipe = holder.value();
                var test = recipe.getHasCauldron().toHasCauldron(Vec3.ZERO);
                if (test.ignited() && !pot.ignited || !pot.large && test.hasMultipleFluidOutputs()
                        || test.consume() < 0 || test.consume() > fluid.getAmount()
                        || test.requiresEmptyCauldron() && !fluid.isEmpty()
                        || !test.requiresEmptyCauldron() && test.hasCheck() && !test.matchesFluid(fluid)
                        || !pot.large && test.hasCheck() && !test.requiresEmptyCauldron() && test.consume() == 0
                            && fluid.getAmount() < 1000) continue;
                List<GenericStack> products;
                if (recipe instanceof SqueezingRecipe) {
                    if (!Hammer.blockInput(items, recipe.getFirstInputBlock())) continue;
                    var anvil = recipe.getHasAnvil();
                    Block hammer = Block.byItem(Workstations.item("transcendence_anvil", 1).getItem());
                    if (anvil.anvil().testWithoutEntity(hammer.defaultBlockState()) == anvil.inverted()) continue;
                    var block = Hammer.resultBlock(recipe);
                    if (block.isEmpty()) continue;
                    products = new ArrayList<>(List.of(Order.item(block)));
                } else {
                    products = Hammer.materials(recipe, items);
                    if (products == null) continue;
                }
                int left = fluid.getAmount() - test.consume();
                if (left > 0) products.add(Order.fluid(fluid.copyWithAmount(left)));
                if (test.chance() < 1 && test.consume() > 0) continue;
                if (test.chance() >= 1) for (var out : test.transforms()) products.add(Order.fluid(out));
                if (!pot.fits(products)) continue;
                var result = Hammer.products(level, order, recipe.getResultItems(), products, source, null);
                if (result == null) continue;
                if (test.chance() < 1 && source != null && level.random.nextFloat() < test.chance()) {
                    var bonus = new ArrayList<>(result.outputs());
                    for (var out : test.transforms()) bonus.add(Order.fluid(out));
                    if (!pot.fits(bonus)) return null;
                    return new VirtualCraftingResult(bonus);
                }
                return result;
            }
        }
        return null;
    }
}
