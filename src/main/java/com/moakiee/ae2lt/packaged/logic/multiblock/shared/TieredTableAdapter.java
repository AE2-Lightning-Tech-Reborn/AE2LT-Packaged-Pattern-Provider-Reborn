package com.moakiee.ae2lt.packaged.logic.multiblock.shared;

import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.applyCraftRemainders;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.assemble;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.assignIngredientsStrict;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.canApplyRemaining;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.canAssignPatternIngredients;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.countNonEmpty;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.currentStacks;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.gridIsEmpty;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.hasSingleItemOutput;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.ingredients;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.outputMatchesBatch;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.recipeMatches;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.remainingItems;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.resultItem;
import static com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.virtualOutputs;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.IItemHandlerModifiable;

import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;

import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchPlan;
import com.moakiee.ae2lt.packaged.logic.multiblock.UnboundedVirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingResult;
import com.moakiee.ae2lt.packaged.logic.multiblock.shared.TableCraftingSupport.BoundRecipe;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.patternprovider.OverloadPatternSemantics;


/** Shared virtual crafting and physical grid collection for the two tiered table families. */
public abstract class TieredTableAdapter implements UnboundedVirtualCraftingAdapter {
    public record TableSpec(Identifier core, int gridSize, int tier) {
        int slots() {
            return gridSize * gridSize;
        }
    }

    private record Binding(TableSpec spec, List<BoundRecipe> recipes) {}

    private final Identifier recipeType;
    private final Map<Identifier, TableSpec> tables;
    private final Identifier basicCore;

    protected TieredTableAdapter(Identifier recipeType, Map<Identifier, TableSpec> tables, Identifier basicCore) {
        this.recipeType = recipeType;
        this.tables = tables;
        this.basicCore = basicCore;
    }

    protected abstract boolean supports(BlockEntity blockEntity);

    @Nullable
    protected abstract IItemHandler inventory(BlockEntity blockEntity);

    @Nullable
    protected abstract CraftingInput createInput(TableSpec table, List<ItemStack> stacks);

    @Nullable
    protected Integer recipeWidth(Recipe<?> recipe) {
        return RecipeCompat26.recipeWidth(recipe);
    }

    protected abstract int top(CraftingInput input);

    protected abstract int left(CraftingInput input);

    protected boolean acceptsTier(TableSpec table, Recipe<?> recipe) {
        return true;
    }

    @Override
    public final int priority() {
        return 100;
    }

    @Nullable
    private TableSpec tableSpec(BlockState state) {
        return tables.get(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
    }

    @Override
    public final boolean recognizesMain(ServerLevel level, BlockPos pos, @Nullable BlockEntity be) {
        return be != null && ModList.get().isLoaded(recipeType.getNamespace())
                && tableSpec(be.getBlockState()) != null && supports(be);
    }

    @Override
    public final Identifier requiredAdapterId(ServerLevel level, BlockPos pos) {
        var spec = tableSpec(level.getBlockState(pos));
        return spec == null ? basicCore : spec.core();
    }

    private List<RecipeHolder<?>> recipes(ServerLevel level) {
        return BuiltInRegistries.RECIPE_TYPE.getOptional(recipeType)
                .map(type -> RecipeCompat26.byType(level, type))
                .orElse(List.of());
    }

    @Override
    @Nullable
    public final BindingResult bind(ServerLevel level, BlockPos mainPos, IPatternDetails pattern) {
        var be = level.getBlockEntity(mainPos);
        if (be == null || !recognizesMain(level, mainPos, be) || !hasSingleItemOutput(pattern)) {
            return null;
        }
        var spec = tableSpec(be.getBlockState());
        var patternOut = pattern.getOutputs().getFirst();
        if (!(patternOut.what() instanceof AEItemKey patternOutKey) || patternOut.amount() <= 0) {
            return null;
        }
        long patternOutAmount = patternOut.amount();

        boolean idOnlyOutput = OverloadPatternSemantics.isIdOnlyOutput(pattern, 0);
        var candidates = new ArrayList<BoundRecipe>();

        for (var holder : recipes(level)) {
            var recipe = holder.value();
            if (!acceptsTier(spec, recipe)) {
                continue;
            }
            var resultPreview = resultItem(recipe, level);
            if (resultPreview == null || resultPreview.isEmpty()) {
                continue;
            }
            if (resultPreview.getItem() != patternOutKey.getItem()) {
                continue;
            }
            if (!idOnlyOutput && !patternOutKey.equals(AEItemKey.of(resultPreview))) {
                continue;
            }

            int resultCount = resultPreview.getCount();
            if (resultCount <= 0 || patternOutAmount % resultCount != 0) {
                continue;
            }
            long k = patternOutAmount / resultCount;
            if (k <= 0 || k > Integer.MAX_VALUE) {
                continue;
            }

            var ingredients = ingredients(recipe);
            if (ingredients == null) {
                continue;
            }
            int nonEmpty = countNonEmpty(ingredients);
            if (nonEmpty == 0 || nonEmpty > spec.slots()) {
                continue;
            }

            if (!canAssignPatternIngredients(ingredients, pattern, k)) {
                continue;
            }

            candidates.add(new BoundRecipe(holder, (int) k));
        }
        if (candidates.isEmpty()) {
            return null;
        }
        // Keep all matching recipes until the concrete component-bearing inputs are available.
        return new BindingResult(new Binding(spec, List.copyOf(candidates)), BindingMode.VIRTUAL);
    }

    @Override
    public final boolean canDispatch(ServerLevel level, BlockPos mainPos, Object handle) {
        return true;
    }

    @Override
    @Nullable
    public final DispatchPlan planWithBinding(
            ServerLevel level,
            BlockPos mainPos,
            IPatternDetails pattern,
            KeyCounter[] inputs,
            Object handle,
            IActionSource source
    ) {
        return null;
    }

    @Override
    @Nullable
    public final VirtualCraftingResult planVirtualWithBinding(
            ServerLevel level,
            BlockPos mainPos,
            IPatternDetails pattern,
            KeyCounter[] inputs,
            Object handle,
            IActionSource source
    ) {
        if (!(handle instanceof Binding binding)) {
            return null;
        }
        var spec = binding.spec();
        var be = level.getBlockEntity(mainPos);
        if (be == null || !recognizesMain(level, mainPos, be) || tableSpec(be.getBlockState()) != spec) {
            return null;
        }
        var handler = inventory(be);
        if (handler == null || handler.getSlots() < spec.slots() || !gridIsEmpty(handler, spec.slots())) {
            return null;
        }

        var available = TableCraftingSupport.collectInputs(inputs);
        if (available == null) {
            return null;
        }
        for (var candidate : binding.recipes()) {
            if (!candidate.isCurrent(level)) {
                continue;
            }
            var result = planRecipe(level, pattern, available, spec, candidate);
            if (result != null) {
                return result;
            }
        }
        return null;
    }

    @Nullable
    private VirtualCraftingResult planRecipe(
            ServerLevel level,
            IPatternDetails pattern,
            LinkedHashMap<AEItemKey, Long> available,
            TableSpec spec,
            BoundRecipe candidate
    ) {
        var ingredients = ingredients(candidate.recipe());
        if (ingredients == null) {
            return null;
        }
        int nonEmpty = countNonEmpty(ingredients);
        if (nonEmpty == 0 || nonEmpty > spec.slots()) {
            return null;
        }

        int k = candidate.craftRatio();
        var perCraftStacks = assignIngredientsStrict(ingredients, available, k);
        if (perCraftStacks == null) {
            return null;
        }

        var width = recipeWidth(candidate.recipe());
        if (width != null && width > 0 && Math.ceilDiv(ingredients.size(), width) > spec.gridSize()) {
            return null;
        }
        var planned = TableCraftingSupport.layoutGrid(ingredients, perCraftStacks, spec.gridSize(), width);
        if (planned == null) {
            return null;
        }

        var input = createInput(spec, planned);
        if (input == null || !recipeMatches(candidate.recipe(), input, level)) {
            return null;
        }

        var result = assemble(candidate.recipe(), input, level);
        if (result == null || result.isEmpty()) {
            return null;
        }
        long totalCount = (long) k * result.getCount();
        if (totalCount <= 0 || totalCount > Integer.MAX_VALUE) {
            return null;
        }
        if (!outputMatchesBatch(pattern, result, totalCount)) {
            return null;
        }

        var remaining = remainingItems(candidate.recipe(), input);
        if (remaining == null) {
            return null;
        }

        return new VirtualCraftingResult(virtualOutputs(result, remaining, k));
    }

    @Override
    public final List<GenericStack> extractOutputs(
            ServerLevel level,
            BlockPos mainPos,
            AllowedOutputFilter filter,
            IActionSource source
    ) {
        var be = level.getBlockEntity(mainPos);
        if (be == null || !recognizesMain(level, mainPos, be)) {
            return List.of();
        }

        var spec = tableSpec(be.getBlockState());
        var handler = inventory(be);
        if (spec == null || !(handler instanceof IItemHandlerModifiable modifiable)
                || handler.getSlots() < spec.slots() || gridIsEmpty(handler, spec.slots())) {
            return List.of();
        }

        var input = createInput(spec, currentStacks(handler, spec.slots()));
        if (input == null) {
            return List.of();
        }

        var recipe = findMatchingRecipe(level, input);
        if (recipe == null) {
            return List.of();
        }

        var result = assemble(recipe, input, level);
        if (result == null || result.isEmpty()) {
            return List.of();
        }

        var key = AEItemKey.of(result);
        if (!allowsAutoReturn(level, mainPos, filter, key)) {
            return List.of();
        }

        var remaining = remainingItems(recipe, input);
        if (remaining == null) {
            return List.of();
        }
        int top = top(input);
        int left = left(input);
        if (!canApplyRemaining(handler, spec.gridSize(), input, remaining, top, left)) {
            return List.of();
        }
        applyCraftRemainders(modifiable, spec.gridSize(), input, remaining, top, left);
        return List.of(new GenericStack(key, result.getCount()));
    }

    @Nullable
    private Recipe<?> findMatchingRecipe(ServerLevel level, CraftingInput input) {
        for (var holder : recipes(level)) {
            if (recipeMatches(holder.value(), input, level)) {
                return holder.value();
            }
        }
        return null;
    }
}
