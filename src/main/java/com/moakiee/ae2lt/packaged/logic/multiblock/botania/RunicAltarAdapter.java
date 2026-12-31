package com.moakiee.ae2lt.packaged.logic.multiblock.botania;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.gameevent.GameEvent;

import appeng.api.config.Actionable;
import appeng.api.crafting.IPatternDetails;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;

import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.item.AdapterIds;
import com.moakiee.ae2lt.packaged.logic.multiblock.AdapterPersistentScope;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchPlan;
import com.moakiee.ae2lt.packaged.logic.multiblock.InsertionStrategy;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.TargetSlot;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingResult;

/**
 * The altar receives physical ingredients and charges from mana spreaders.
 * Livingrock is debited separately. Only the provider that paid for the
 * craft may collect the result and the recipe's returned runes.
 */
public final class RunicAltarAdapter implements MultiblockAdapter {

    /**
     * Namespaced flag key, stored on the provider via the
     * {@link AdapterPersistentScope} handed in by
     * {@link #planWithBinding(ServerLevel, BlockPos, IPatternDetails, KeyCounter[], Object, IActionSource, AdapterPersistentScope)}
     * / {@link #extractOutputs(ServerLevel, BlockPos, AllowedOutputFilter, IActionSource, AdapterPersistentScope)}.
     * Set when the dispatch successfully debits a livingrock from AE; cleared
     * by {@code extractOutputs} after it finishes harvesting the recipe.
     *
     * <p>We deliberately store this on the provider rather than on the altar
     * BE: Botania's {@code SimpleInventoryBlockEntity#saveAdditional} doesn't
     * call {@code super}, which silently drops NeoForge's {@code NeoForgeData}
     * + {@code attachments} blobs on disk save &mdash; any flag we tried to
     * stash on the altar would survive memory only, not the next world load.
     *
     * <p>Anchoring the flag on the provider also captures the right ownership:
     * "this craft was paid for by <i>us</i>" is a fact about the provider's
     * accounting, not about the altar; the altar by itself can't tell whether
     * its ingredients came from AE or a player's hand.
     */
    private static final String REAGENT_DISPATCHED_FLAG = "botania_runic_altar:reagent_dispatched";

    @Override
    public int priority() {
        return 100;
    }

    @Override
    public boolean recognizesMain(ServerLevel level, BlockPos pos, @Nullable BlockEntity be) {
        return BotaniaReflection.isRunicAltar(be);
    }

    @Override
    public ResourceLocation requiredAdapterId(ServerLevel level, BlockPos pos) {
        return AdapterIds.BOTANIA_RUNIC_ALTAR;
    }

    @Override
    @Nullable
    public BindingResult bind(ServerLevel level, BlockPos mainPos, IPatternDetails pattern) {
        var be = level.getBlockEntity(mainPos);
        if (!recognizesMain(level, mainPos, be)) {
            return null;
        }
        // findRunicAltarByOutput validates the pattern outputs against
        // primary + every catalyst (each amount 1, K=1). It returns
        // null when the pattern misses a catalyst, declares an extra
        // entry, or amounts don't match &mdash; so no separate primary
        // amount check is needed here.
        var holder = BotaniaRecipeLookup.findRunicAltarByOutput(level, pattern);
        if (holder == null) {
            return null;
        }
        // Sanity gate: every recipe ingredient (runes + catalysts +
        // reagent) must be coverable by the pattern's inputs; otherwise
        // refuse to bind so the CPU never schedules a craft that plan
        // can't satisfy.
        if (!patternInputsCoverRecipe(pattern, holder.value())) {
            return null;
        }
        return new BindingResult(new RunicBindHandle(holder), BindingMode.REAL);
    }

    /**
     * Per-ingredient existence check: each recipe ingredient (runes +
     * catalysts + reagent) must have at least one pattern input whose
     * item key passes {@code ingredient.test(key.toStack(1))}.
     * Quantities are enforced later at plan time.
     */
    private static boolean patternInputsCoverRecipe(IPatternDetails pattern,
                                                    net.minecraft.world.item.crafting.Recipe<?> recipe) {
        var patternInputs = pattern.getInputs();
        if (patternInputs == null || patternInputs.length == 0) {
            return false;
        }
        var allIngredients = new ArrayList<Ingredient>(recipe.getIngredients());
        var extra = BotaniaReflection.extraAltarInputs(recipe);
        if (extra == null) return false;
        allIngredients.addAll(extra);
        var reagent = BotaniaReflection.recipeReagent(recipe);
        if (reagent == null) return false;
        if (!reagent.isEmpty()) {
            allIngredients.add(reagent);
        }
        for (var ing : allIngredients) {
            if (ing.isEmpty()) {
                continue;
            }
            boolean satisfied = false;
            for (var patternInput : patternInputs) {
                if (patternInput == null) {
                    continue;
                }
                var possible = patternInput.getPossibleInputs();
                if (possible == null) {
                    continue;
                }
                for (var stack : possible) {
                    if (!(stack.what() instanceof AEItemKey itemKey)) {
                        continue;
                    }
                    if (ing.test(itemKey.toStack(1))) {
                        satisfied = true;
                        break;
                    }
                }
                if (satisfied) {
                    break;
                }
            }
            if (!satisfied) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean canDispatch(ServerLevel level, BlockPos mainPos, Object handle) {
        if (!(handle instanceof RunicBindHandle)) {
            return false;
        }
        var be = level.getBlockEntity(mainPos);
        if (!BotaniaReflection.isRunicAltar(be)) {
            return false;
        }
        // Idle = no current recipe + zero mana progress + empty inventory.
        if (BotaniaReflection.altarCurrentRecipe(be) != null) {
            return false;
        }
        if (BotaniaReflection.altarMana(be) != 0 || BotaniaReflection.altarManaToGet(be) != 0) {
            return false;
        }
        var inv = BotaniaReflection.simpleInventoryContainer(be);
        return inv != null && containerEmpty(inv);
        // Note: stale {@code REAGENT_DISPATCHED_FLAG} entries on the
        // provider are harmless here. {@link #planWithBinding}'s onCommit
        // calls {@code setFlag} unconditionally, which is idempotent, so a
        // residual flag from a previous craft that was finished externally
        // (player used a wand themselves between dispatch and extract scan)
        // simply gets overwritten on the next successful dispatch.
    }

    @Override
    @Nullable
    public DispatchPlan planWithBinding(ServerLevel level, BlockPos mainPos,
                                        IPatternDetails pattern, KeyCounter[] inputs,
                                        Object handle, IActionSource source) {
        return planWithBinding(level, mainPos, pattern, inputs, handle, source, AdapterPersistentScope.NOOP);
    }

    @Override
    @Nullable
    public DispatchPlan planWithBinding(ServerLevel level, BlockPos mainPos,
                                        IPatternDetails pattern, KeyCounter[] inputs,
                                        Object handle, IActionSource source,
                                        AdapterPersistentScope scope) {
        if (!(handle instanceof RunicBindHandle bind)) {
            return null;
        }
        var be = level.getBlockEntity(mainPos);
        if (!BotaniaReflection.isRunicAltar(be)) {
            return null;
        }
        var inv = BotaniaReflection.simpleInventoryContainer(be);
        if (inv == null || !containerEmpty(inv)) {
            return null;
        }

        var recipe = bind.holder().value();
        var extra = BotaniaReflection.extraAltarInputs(recipe);
        var reagent = BotaniaReflection.recipeReagent(recipe);
        if (extra == null || reagent == null) return null;
        boolean hasReagent = !reagent.isEmpty();
        var inventorySlotIngredients = new ArrayList<Ingredient>(recipe.getIngredients());
        inventorySlotIngredients.addAll(extra);

        var allList = new ArrayList<Ingredient>(inventorySlotIngredients);
        if (hasReagent) {
            allList.add(reagent);
        }
        var assignment = pickKeyCounterStacks(allList, inputs);
        if (assignment == null || assignment.isEmpty()) {
            return null;
        }

        int nonEmptyInventoryCount = 0;
        for (var ing : inventorySlotIngredients) {
            if (!ing.isEmpty()) {
                nonEmptyInventoryCount++;
            }
        }
        int expectedAssignmentSize = nonEmptyInventoryCount + (hasReagent ? 1 : 0);
        if (assignment.size() != expectedAssignmentSize) {
            return null;
        }
        if (nonEmptyInventoryCount > inv.getContainerSize()
                || !BotaniaReflection.matchesRuneReturns(recipe, assignment.subList(0, nonEmptyInventoryCount),
                        pattern.getOutputs())) {
            return null;
        }

        var targets = new ArrayList<TargetSlot>(assignment.size());
        for (int i = 0; i < nonEmptyInventoryCount; i++) {
            var stack = assignment.get(i);
            int slot = i;
            targets.add(new TargetSlot(
                    level, mainPos, null,
                    List.of(new GenericStack(AEItemKey.of(stack), stack.getCount())),
                    InsertionStrategy.CUSTOM,
                    altarSlotInserter(level, mainPos, slot, stack)));
        }
        if (hasReagent) {
            var reagentStack = assignment.get(nonEmptyInventoryCount);
            targets.add(new TargetSlot(
                    level, mainPos, null,
                    List.of(new GenericStack(AEItemKey.of(reagentStack), reagentStack.getCount())),
                    InsertionStrategy.CUSTOM,
                    reagentVoidInserter()));
        }
        return new DispatchPlan(List.copyOf(targets), () -> {
            // After all slots are populated mark the BE dirty so it syncs to
            // clients and re-runs serverTick logic on the next tick. Use
            // sendBlockUpdated so the client repaints the hovering
            // ingredient renderer on the same tick the items appear &mdash;
            // setChanged alone only writes to disk, the player wouldn't
            // see anything until the chunk loaded again.
            var beAfter = level.getBlockEntity(mainPos);
            if (beAfter != null) {
                beAfter.setChanged();
                var state = beAfter.getBlockState();
                level.sendBlockUpdated(mainPos, state, state, 3);
            }
            // Record that *this* dispatch debited a livingrock from AE.
            // extractOutputs will only harvest products when the flag is
            // set on the provider, so a player who hand-tossed materials
            // without a livingrock cannot have their pending craft silently
            // siphoned away by our auto-return scan. Storing on the
            // provider (via scope) rather than on the altar BE side-steps
            // Botania's SimpleInventoryBlockEntity.saveAdditional skipping
            // super, which would otherwise drop NeoForge customPersistentData
            // and attachment NBT on disk save.
            scope.setFlag(mainPos, REAGENT_DISPATCHED_FLAG);
        });
    }

    @Override
    public List<GenericStack> extractOutputs(ServerLevel level, BlockPos mainPos,
                                             AllowedOutputFilter filter,
                                             IActionSource source) {
        return extractOutputs(level, mainPos, filter, source, AdapterPersistentScope.NOOP);
    }

    @Override
    public List<GenericStack> extractOutputs(ServerLevel level, BlockPos mainPos,
                                             AllowedOutputFilter filter,
                                             IActionSource source,
                                             AdapterPersistentScope scope) {
        var be = level.getBlockEntity(mainPos);
        if (!BotaniaReflection.isRunicAltar(be)) {
            return List.of();
        }
        int mana = BotaniaReflection.altarMana(be);
        int manaToGet = BotaniaReflection.altarManaToGet(be);
        if (manaToGet <= 0 || mana < manaToGet) {
            return List.of();
        }
        // Gate: only proceed if *we* dispatched the reagent for this craft.
        // The flag is set on the provider in planWithBinding's onCommit.
        // When a player hand-tossed ingredients + catalysts onto the altar
        // (without throwing a livingrock and using their wand), the flag
        // stays false and we leave the altar alone so the player can finish
        // the craft themselves. This also handles the "inv was loaded
        // from disk with no associated dispatch" case after server restart
        // in a way that errs toward the player.
        if (!scope.hasFlag(mainPos, REAGENT_DISPATCHED_FLAG)) {
            return List.of();
        }

        var inv = BotaniaReflection.simpleInventoryContainer(be);
        if (inv == null) return List.of();
        var currentRecipe = BotaniaReflection.chargedAltarRecipe(level, be, inv);
        if (currentRecipe == null) return List.of();
        ItemStack result;
        try {
            result = currentRecipe.value().getResultItem(level.registryAccess());
        } catch (RuntimeException | LinkageError ignored) {
            return List.of();
        }
        if (result == null || result.isEmpty()) {
            return List.of();
        }
        var resultKey = AEItemKey.of(result);
        var catalystStacks = BotaniaReflection.altarRemainders(currentRecipe.value(), be, inv);
        if (catalystStacks == null) return List.of();
        inv.clearContent();
        BotaniaReflection.altarResetState(be);
        be.setChanged();
        // Clear the dispatch flag now that this craft is fully harvested,
        // freeing the (provider, altarPos) slot in the scope so the next
        // dispatch's onCommit can flip it back on cleanly.
        scope.clearFlag(mainPos, REAGENT_DISPATCHED_FLAG);
        // Force a BE update packet to the client so the rendered
        // inventory contents (the petals + runes hovering above the
        // altar) clear in the same tick the craft "finished".
        // setChanged() alone only marks the chunk dirty; client
        // rendering doesn't refresh until a sendBlockUpdated. Botania
        // itself does the same after addItem path B.
        var altarState = be.getBlockState();
        level.sendBlockUpdated(mainPos, altarState, altarState, 3);

        // Replay the audio/visual cues that Botania's own onUsedByWand
        // emits after finishing a craft:
        //   - BLOCK_ACTIVATE game event so vibration / Allay listeners
        //     pick up the moment of completion.
        //   - blockEvent(eventId=1, data=60): triggerEvent sets
        //     cooldown=60, matching the post-craft "rest" period before
        //     the altar can be used again. Without this, automation
        //     could re-dispatch into a 'still settling' altar.
        //   - blockEvent(eventId=2, data=0): triggerEvent dispatches
        //     25 sparkle particles + the runeAltarCraft subtitle to
        //     every client tracking this chunk. We deliberately delegate
        //     to Botania's existing client-side trigger so any future
        //     particle/sound retune in upstream Botania flows through
        //     unchanged.
        var altarBlock = altarState.getBlock();
        level.gameEvent(null, GameEvent.BLOCK_ACTIVATE, mainPos);
        level.blockEvent(mainPos, altarBlock, 1, 60);
        level.blockEvent(mainPos, altarBlock, 2, 0);

        var outputs = new ArrayList<GenericStack>(1 + catalystStacks.size());
        outputs.add(new GenericStack(resultKey, result.getCount()));
        for (var stack : catalystStacks) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            outputs.add(new GenericStack(AEItemKey.of(stack), stack.getCount()));
        }
        return List.copyOf(outputs);
    }

    /**
     * Greedy per-ingredient assignment: each non-empty ingredient
     * consumes one matching item from the runtime {@link KeyCounter}
     * via NBT-strict {@code ingredient.test(key.toStack(1))}. The
     * KeyCounter must be drained exactly (no swallowing).
     */
    @Nullable
    private static List<ItemStack> pickKeyCounterStacks(List<Ingredient> ingredients, KeyCounter[] inputs) {
        var available = new LinkedHashMap<AEItemKey, Long>();
        for (var counter : inputs) {
            for (var entry : counter) {
                if (!(entry.getKey() instanceof AEItemKey itemKey)) {
                    return null;
                }
                long amt = entry.getLongValue();
                if (amt <= 0) {
                    continue;
                }
                available.merge(itemKey, amt, Math::addExact);
            }
        }
        if (available.isEmpty()) {
            return null;
        }
        var stacks = new ArrayList<ItemStack>();
        for (var ing : ingredients) {
            if (ing.isEmpty()) {
                continue;
            }
            ItemStack picked = null;
            AEItemKey chosenItem = null;
            for (var entry : available.entrySet()) {
                if (entry.getValue() < 1L) {
                    continue;
                }
                var key = entry.getKey();
                if (key == null) {
                    continue;
                }
                var candidate = key.toStack(1);
                if (!ing.test(candidate)) {
                    continue;
                }
                picked = candidate;
                chosenItem = entry.getKey();
                break;
            }
            if (picked == null) {
                return null;
            }
            long remaining = available.get(chosenItem) - 1L;
            if (remaining == 0) {
                available.remove(chosenItem);
            } else {
                available.put(chosenItem, remaining);
            }
            stacks.add(picked);
        }
        for (var v : available.values()) {
            if (v > 0) {
                return null;
            }
        }
        return stacks;
    }

    private java.util.function.BiFunction<GenericStack, Actionable, Long> altarSlotInserter(
            ServerLevel level, BlockPos mainPos, int slot, ItemStack stack) {
        return (target, actionable) -> {
            if (actionable.isSimulate()) {
                return target.amount();
            }
            var be = level.getBlockEntity(mainPos);
            if (!BotaniaReflection.isRunicAltar(be)) {
                return 0L;
            }
            var inv = BotaniaReflection.simpleInventoryContainer(be);
            if (inv == null || slot >= inv.getContainerSize()) {
                return 0L;
            }
            if (!inv.getItem(slot).isEmpty()) {
                return 0L;
            }
            inv.setItem(slot, stack.copy());
            return target.amount();
        };
    }

    /**
     * "Void" inserter for the reagent slot: tells the dispatch
     * executor the slot accepted the full stack so AE debits the
     * livingrock from the network, but never actually writes it
     * anywhere. The altar's inventory therefore stays {@code matches}
     * against the recipe's {@code getIngredients()}, and the reagent
     * counts as "the player held it in their hand and consumed it" for
     * the virtual extract.
     */
    private java.util.function.BiFunction<GenericStack, Actionable, Long> reagentVoidInserter() {
        return (target, actionable) -> target.amount();
    }

    private static boolean containerEmpty(Container container) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (!container.getItem(i).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private record RunicBindHandle(RecipeHolder<?> holder) {
    }
}
