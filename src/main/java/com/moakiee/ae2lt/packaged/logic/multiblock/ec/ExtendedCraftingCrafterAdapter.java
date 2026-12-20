package com.moakiee.ae2lt.packaged.logic.multiblock.ec;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchPlan;
import com.moakiee.ae2lt.packaged.logic.multiblock.InsertionStrategy;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.TargetSlot;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingResult;
import com.moakiee.ae2lt.packaged.logic.multiblock.shared.CucumberInventoryAccess;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.logic.multiblock.shared.RecipeCompat26;
import com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import org.jetbrains.annotations.Nullable;

/** Both EC crafters use a 3x3 input grid and a single output slot. */
abstract class ExtendedCraftingCrafterAdapter implements MultiblockAdapter {
    private static final int GRID_WIDTH = 3;
    private static final int OUTPUT_SLOT = GRID_WIDTH * GRID_WIDTH;
    private final Identifier machine;
    private final Identifier core;

    ExtendedCraftingCrafterAdapter(String path, Identifier core) {
        this.machine = Identifier.fromNamespaceAndPath("extendedcrafting", path);
        this.core = core;
    }

    @Override
    public int priority() {
        return 100;
    }

    @Override
    public boolean recognizesMain(ServerLevel level, BlockPos pos, BlockEntity be) {
        return be != null && machine.equals(BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()));
    }

    @Override
    public Identifier requiredAdapterId(ServerLevel level, BlockPos pos) {
        return core;
    }

    @Override
    @Nullable
    public BindingResult bind(ServerLevel level, BlockPos mainPos, IPatternDetails pattern) {
        if (!recognizesMain(level, mainPos, level.getBlockEntity(mainPos))
                || !TableCraftingSupport.hasSingleItemOutput(pattern)) {
            return null;
        }
        var type = BuiltInRegistries.RECIPE_TYPE.getOptional(machine);
        if (type.isEmpty()) {
            return null;
        }
        for (var holder : RecipeCompat26.byType(level, type.get())) {
            var recipe = holder.value();
            var result = TableCraftingSupport.resultItem(recipe, level);
            if (result != null && TableCraftingSupport.outputMatchesBatch(pattern, result, result.getCount())) {
                return new BindingResult(new Binding(machine, recipe), BindingMode.REAL);
            }
        }
        return null;
    }

    @Override
    public boolean canDispatch(ServerLevel level, BlockPos mainPos, Object handle) {
        var be = level.getBlockEntity(mainPos);
        if (!(handle instanceof Binding binding) || !machine.equals(binding.machine())
                || !recognizesMain(level, mainPos, be)) {
            return false;
        }
        var inventory = CucumberInventoryAccess.get(be);
        return inventory != null && inventory.getSlots() > OUTPUT_SLOT
                && TableCraftingSupport.gridIsEmpty(inventory, OUTPUT_SLOT + 1);
    }

    @Override
    @Nullable
    public DispatchPlan planWithBinding(
            ServerLevel level,
            BlockPos mainPos,
            IPatternDetails pattern,
            KeyCounter[] inputs,
            Object handle,
            IActionSource source
    ) {
        if (!(handle instanceof Binding binding) || !machine.equals(binding.machine())) {
            return null;
        }
        var be = level.getBlockEntity(mainPos);
        if (!recognizesMain(level, mainPos, be)) {
            return null;
        }
        var inventory = CucumberInventoryAccess.get(be);
        if (inventory == null || inventory.getSlots() <= OUTPUT_SLOT) {
            return null;
        }
        var grid = assignGrid(binding.recipe(), inputs);
        if (grid == null) {
            return null;
        }
        var targets = new ArrayList<TargetSlot>();
        for (int slot = 0; slot < grid.size(); slot++) {
            var stack = grid.get(slot);
            if (stack.isEmpty()) {
                continue;
            }
            var key = AEItemKey.of(stack);
            targets.add(new TargetSlot(
                    level, mainPos, null, List.of(new GenericStack(key, 1)),
                    InsertionStrategy.CUSTOM, gridInserter(level, mainPos, slot, key)
            ));
        }
        return targets.isEmpty() ? null : new DispatchPlan(List.copyOf(targets), null);
    }

    @Nullable
    private static List<ItemStack> assignGrid(Recipe<?> recipe, KeyCounter[] inputs) {
        var ingredients = TableCraftingSupport.ingredients(recipe);
        if (ingredients == null || ingredients.size() > OUTPUT_SLOT) {
            return null;
        }
        var available = TableCraftingSupport.collectInputs(inputs);
        if (available == null) {
            return null;
        }
        var assigned = TableCraftingSupport.assignIngredientsStrict(ingredients, available, 1);
        if (assigned == null) {
            return null;
        }

        var width = RecipeCompat26.recipeWidth(recipe);
        if (width == null && ingredients.size() == OUTPUT_SLOT) {
            width = GRID_WIDTH;
        }
        return TableCraftingSupport.layoutGrid(ingredients, assigned, GRID_WIDTH, width);
    }

    @Override
    public List<GenericStack> extractOutputs(ServerLevel level, BlockPos mainPos,
                                             AllowedOutputFilter filter,
                                             IActionSource source) {
        var be = level.getBlockEntity(mainPos);
        if (!recognizesMain(level, mainPos, be)) {
            return List.of();
        }
        var inv = CucumberInventoryAccess.get(be);
        if (inv == null || inv.getSlots() <= OUTPUT_SLOT) {
            return List.of();
        }

        var stack = inv.getStackInSlot(OUTPUT_SLOT);
        if (stack.isEmpty()) {
            return List.of();
        }

        var key = AEItemKey.of(stack);
        if (!allowsAutoReturn(level, mainPos, filter, key)) {
            return List.of();
        }

        if (!(inv instanceof IItemHandlerModifiable modifiable)) {
            return List.of();
        }
        var copy = stack.copy();
        modifiable.setStackInSlot(OUTPUT_SLOT, ItemStack.EMPTY);
        be.setChanged();
        return List.of(new GenericStack(AEItemKey.of(copy), copy.getCount()));
    }

    private BiFunction<GenericStack, Actionable, Long> gridInserter(
            ServerLevel level, BlockPos pos, int slot, AEItemKey key) {
        return (stack, mode) -> {
            if (stack.amount() != 1 || !key.equals(stack.what())) {
                return 0L;
            }
            var be = level.getBlockEntity(pos);
            if (!recognizesMain(level, pos, be)) {
                return 0L;
            }
            var inv = CucumberInventoryAccess.get(be);
            if (!(inv instanceof IItemHandlerModifiable modifiable)) {
                return 0L;
            }
            if (modifiable.getSlots() <= slot) {
                return 0L;
            }
            if (!modifiable.getStackInSlot(slot).isEmpty()) {
                return 0L;
            }
            if (mode == Actionable.MODULATE) {
                modifiable.setStackInSlot(slot, key.toStack(1));
                be.setChanged();
            }
            return 1L;
        };
    }

    private record Binding(Identifier machine, Recipe<?> recipe) {}
}
