package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import java.util.*;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import dev.anvilcraft.lib.v2.multiblock.dynamic.definition.MultiblockDefinition;
import dev.anvilcraft.lib.v2.util.predicate.BlockStatePredicate;
import dev.dubhe.anvilcraft.init.recipe.ModRecipeTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Block;

public final class Structures {
    public static final ResourceLocation GIANT_CORE_RECIPE =
            ResourceLocation.parse("ae2ltpp:packaged_core/anvilcraft_giant_packaged_core");

    private Structures() {}

    // A full 3x3x3 giant anvil or ring is placed and dropped as one item.
    public static Optional<BlockStatePredicate> multipartIngredient(MultiblockDefinition stage) {
        var cells = stage.definition().values();
        if (cells.size() != 27) return Optional.empty();
        var first = cells.iterator().next();
        if (first.getBlocks().size() != 1 || !isMultipart(first.getBlocks().get(0).value())) return Optional.empty();
        return cells.stream().allMatch(p -> p.getBlocks().equals(first.getBlocks())
                && !p.requiresBlockEntity() && p.getProperties().isEmpty()) ? Optional.of(first) : Optional.empty();
    }

    static VirtualCraftingResult match(ServerLevel level, String name, Order order) {
        if (!order.fluids().isEmpty()) return null;
        var manager = level.getRecipeManager();
        if (name.equals("space_overcompressor")) {
            for (var holder : manager.getAllRecipesFor(ModRecipeTypes.MULTIBLOCK_TYPE.get())) {
                var recipe = holder.value();
                if (order.produces(recipe.getResultItem(level.registryAccess()))
                        && matches(order, List.of(recipe.getPattern()))) return order.success();
            }
        } else if (name.equals("spacetime_supercomputer")) {
            for (var holder : manager.getAllRecipesFor(ModRecipeTypes.MULTIBLOCK_4D_TYPE.get())) {
                var recipe = holder.value();
                if (order.produces(recipe.result) && matches(order, recipe.definitions)) return order.success();
            }
        }
        return null;
    }

    private static boolean matches(Order order, List<MultiblockDefinition> stages) {
        var slots = new ArrayList<BlockStatePredicate>();
        for (var stage : stages) {
            var cells = stage.definition().values();
            if (cells.isEmpty()) return false;
            var whole = multipartIngredient(stage);
            if (whole.isPresent()) {
                slots.add(whole.get());
            } else {
                for (var cell : cells) {
                    if (cell.requiresBlockEntity()) return false;
                    if (!cell.testWithoutEntity(net.minecraft.world.level.block.Blocks.AIR.defaultBlockState())) slots.add(cell);
                }
            }
        }
        var stacks = Order.items(order.inputs());
        if (slots.isEmpty() || stacks.stream().mapToLong(ItemStack::getCount).sum() != slots.size()) return false;
        var blocks = new ArrayList<Block>();
        for (var stack : stacks) {
            if (!(stack.getItem() instanceof BlockItem item)) return false;
            for (int i = 0; i < stack.getCount(); i++) blocks.add(item.getBlock());
        }
        // Match occurrences, allowing an earlier tag match to move when a later slot needs that exact block.
        int[] assigned = new int[blocks.size()];
        Arrays.fill(assigned, -1);
        for (int i = 0; i < slots.size(); i++)
            if (!assign(i, slots, blocks, assigned, new boolean[blocks.size()])) return false;
        return true;
    }

    private static boolean isMultipart(Block block) {
        return switch (BuiltInRegistries.BLOCK.getKey(block).toString()) {
            case "anvilcraft:giant_anvil", "anvilcraft:acceleration_ring" -> true;
            default -> false;
        };
    }

    private static boolean assign(int index, List<BlockStatePredicate> slots, List<Block> blocks,
            int[] assigned, boolean[] visited) {
        for (int i = 0; i < blocks.size(); i++) {
            if (visited[i] || blocks.get(i).getStateDefinition().getPossibleStates().stream().noneMatch(slots.get(index)::testWithoutEntity)) continue;
            visited[i] = true;
            if (assigned[i] == -1 || assign(assigned[i], slots, blocks, assigned, visited)) {
                assigned[i] = index;
                return true;
            }
        }
        return false;
    }
}
