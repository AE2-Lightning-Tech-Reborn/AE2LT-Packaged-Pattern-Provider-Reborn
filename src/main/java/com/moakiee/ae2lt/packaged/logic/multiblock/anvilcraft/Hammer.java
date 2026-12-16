package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import java.util.*;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.*;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import dev.anvilcraft.lib.v2.util.predicate.*;
import dev.dubhe.anvilcraft.AnvilCraft;
import dev.dubhe.anvilcraft.block.MassEnergyInverterBlock;
import dev.dubhe.anvilcraft.block.entity.SpaceOvercompressorBlockEntity;
import dev.dubhe.anvilcraft.init.recipe.ModRecipeTypes;
import dev.dubhe.anvilcraft.recipe.anvil.input.ItemProcessInput;
import dev.dubhe.anvilcraft.recipe.anvil.wrap.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.storage.loot.*;
import net.minecraft.world.level.storage.loot.providers.number.*;

final class Hammer {
    static boolean recognizes(ServerLevel level, BlockPos pos, String name) {
        return switch (name) {
            case "space_overcompressor", "stamping_platform", "unpacking_table", "crushing_table", "sifting_table",
                 "minecraft:iron_trapdoor", "minecraft:scaffolding", "minecraft:honeycomb_block", "minecraft:moss_block",
                 "minecraft:grindstone", "royal_grindstone", "frost_grindstone", "ember_grindstone",
                 "transcendence_grindstone", "fish_tank" -> true;
            case "large_cauldron" -> false;
            default -> level.getBlockState(pos).is(BlockTags.CAULDRONS);
        };
    }

    static VirtualCraftingResult match(ServerLevel level, BlockPos pos, String name, Order order, IActionSource source) {
        var items = Order.items(order.inputs());
        var manager = level.getRecipeManager();
        if (name.equals("large_cauldron") || name.equals("fish_tank") || level.getBlockState(pos).is(BlockTags.CAULDRONS))
            return Cauldrons.match(level, pos, name, order, items, source);
        if (!order.fluids().isEmpty() || items.isEmpty()) return null;
        if (name.equals("space_overcompressor")) return mass(level, pos, order, items);
        if (name.equals("stamping_platform")) {
            if (items.size() > dev.dubhe.anvilcraft.block.entity.ProcessingTableBlockEntity.INPUT_SLOTS) return null;
            var input = new ItemProcessInput(items);
            for (var recipe : manager.getRecipesFor(ModRecipeTypes.STAMPING_UNIQUE_ITEMS_TYPE.get(), input, level)) {
                var remainders = items.stream().filter(ItemStack::hasCraftingRemainingItem)
                        .map(ItemStack::getCraftingRemainingItem).filter(stack -> !stack.isEmpty()).map(Order::item).toList();
                var result = products(level, order, recipe.value().results, remainders, source, null);
                if (result != null) return result;
            }
        }
        var type = switch (name) {
            case "stamping_platform" -> ModRecipeTypes.STAMPING_TYPE.get();
            case "crushing_table" -> ModRecipeTypes.ITEM_CRUSH_TYPE.get();
            case "sifting_table", "minecraft:scaffolding" -> ModRecipeTypes.MESH_TYPE.get();
            case "unpacking_table", "minecraft:iron_trapdoor" -> ModRecipeTypes.UNPACK_TYPE.get();
            default -> ModRecipeTypes.BLOCK_SMEAR_TYPE.get();
        };
        for (var holder : manager.getAllRecipesFor(type)) {
            AbstractProcessRecipe<?> recipe = holder.value();
            if (!recipe.getFirstInputBlock().test(level, level.getBlockState(pos), level.getBlockEntity(pos))) continue;
            if (recipe instanceof BlockSmearRecipe) {
                if (recipe.getInputBlocks().size() != 2 || !blockInput(items, recipe.getInputBlocks().getLast())) continue;
                var block = resultBlock(recipe);
                if (!block.isEmpty() && order.produces(block)) return order.success();
                continue;
            }
            var returned = materials(recipe, items);
            if (returned == null) continue;
            var result = products(level, order, recipe.getResultItems(), returned, source,
                    recipe instanceof UnpackRecipe ? items : null);
            if (result != null) return result;
        }
        return null;
    }

    static boolean blockInput(List<ItemStack> items, BlockStatePredicate predicate) {
        return items.size() == 1 && items.getFirst().getCount() == 1 && !predicate.requiresBlockEntity()
                && items.getFirst().getItem() instanceof BlockItem block
                && block.getBlock().getStateDefinition().getPossibleStates().stream().anyMatch(predicate::testWithoutEntity);
    }

    static ItemStack resultBlock(AbstractProcessRecipe<?> recipe) {
        var result = recipe.getFirstResultBlock();
        if (!(result.chance() instanceof ConstantValue value) || value.value() < 1 || result.nbt() != null && !result.nbt().isEmpty())
            return ItemStack.EMPTY;
        return new ItemStack(result.state().getBlock());
    }

    static List<GenericStack> materials(AbstractProcessRecipe<?> recipe, List<ItemStack> items) {
        var requirements = recipe.getDisplayInputItems();
        if (requirements.stream().mapToLong(ItemIngredientPredicate::count).sum()
                != items.stream().mapToLong(ItemStack::getCount).sum()) return null;
        var available = new LinkedHashMap<AEItemKey, Integer>();
        for (var stack : items) available.merge(AEItemKey.of(stack), stack.getCount(), Math::addExact);
        var returned = new ArrayList<GenericStack>();
        for (int i = 0; i < requirements.size(); i++) {
            var requirement = requirements.get(i);
            int need = requirement.count();
            for (var entry : available.entrySet()) {
                if (entry.getValue() <= 0 || !requirement.test(entry.getKey().toStack(need))) continue;
                int take = Math.min(need, entry.getValue());
                if (i >= recipe.getInputItems().size()) returned.add(new GenericStack(entry.getKey(), take));
                entry.setValue(entry.getValue() - take);
                need -= take;
                if (need == 0) break;
            }
            if (need != 0) return null;
        }
        return returned;
    }

    static VirtualCraftingResult products(ServerLevel level, Order order, List<ChanceItemStack> products,
            List<GenericStack> extra, IActionSource source, List<ItemStack> unpack) {
        var fixed = new ArrayList<>(extra);
        var random = new ArrayList<ChanceItemStack>();
        for (var product : products) {
            int minimum;
            if (product.count() instanceof ConstantValue c) minimum = (int) c.value();
            else if (product.count() instanceof UniformGenerator u && u.min() instanceof ConstantValue min)
                minimum = (int) min.value();
            else if (product.count() instanceof BinomialDistributionGenerator) minimum = 0;
            else return null;
            if (!(product.count() instanceof ConstantValue)) random.add(product);
            if (minimum > 0) {
                var out = product.stack().copyWithCount(minimum);
                if (unpack != null && out.is(Workstations.item("fluid_tank", 1).getItem())) {
                    for (var stack : unpack) if (stack.is(Workstations.item("fluid_tank_minecart", 1).getItem()))
                        out.set(DataComponents.BLOCK_ENTITY_DATA, stack.get(DataComponents.BLOCK_ENTITY_DATA));
                }
                fixed.add(Order.item(out));
            }
        }
        if (fixed.isEmpty() || !Order.totals(fixed).equals(Order.totals(order.outputs()))) return null;
        if (source == null || random.isEmpty()) return order.success();
        var loot = new LootContext.Builder(new LootParams(level, Map.of(), Map.of(), 0)).create(Optional.empty());
        for (var product : random) {
            int bonus = product.count().getInt(loot);
            if (product.count() instanceof UniformGenerator u) bonus -= u.min().getInt(loot);
            if (bonus > 0) fixed.add(Order.item(product.stack().copyWithCount(bonus)));
        }
        return new VirtualCraftingResult(fixed);
    }

    private static VirtualCraftingResult mass(ServerLevel level, BlockPos pos, Order order, List<ItemStack> items) {
        if (!(level.getBlockEntity(pos) instanceof SpaceOvercompressorBlockEntity machine)) return null;
        long injected = 0;
        for (var stack : items) {
            var recipe = level.getRecipeManager().getRecipeFor(ModRecipeTypes.MASS_INJECT_TYPE.get(),
                    new SingleRecipeInput(stack), level);
            if (recipe.isEmpty() || recipe.get().value().getMass() <= 0) return null;
            injected = Math.addExact(injected, (long) recipe.get().value().getMass() * stack.getCount());
        }
        if (MassEnergyInverterBlock.hasAdjacentInverter(level, pos)) injected = Math.multiplyExact(injected, 2);
        long before = machine.getStoredMass();
        long total = Math.addExact(before, injected);
        long unit = SpaceOvercompressorBlockEntity.NEUTRONIUM_INGOT_MASS;
        int limit = AnvilCraft.CONFIG.machines.spaceOvercompressorMaxOutputPerTime;
        int guaranteed = Math.toIntExact(Math.min(limit, injected / unit));
        if (before < 0 || guaranteed <= 0 || !order.produces(Workstations.item("neutronium_ingot", guaranteed))) return null;
        int count = Math.toIntExact(Math.min(limit, total / unit));
        long remaining = total - count * unit;
        return new VirtualCraftingResult(List.of(Order.item(Workstations.item("neutronium_ingot", count))), retain -> {
            if (level.getBlockEntity(pos) != machine || machine.getStoredMass() != before) return false;
            // injectMass also spawns item entities. Only persist the remainder, provider owns the products.
            var tag = machine.saveWithoutMetadata(level.registryAccess());
            tag.putLong("storedMass", remaining);
            machine.loadAdditional(tag, level.registryAccess());
            machine.setChanged();
            return true;
        });
    }
}
