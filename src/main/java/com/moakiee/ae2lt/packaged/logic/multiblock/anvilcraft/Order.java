package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import java.util.*;
import appeng.api.crafting.IPatternDetails;
import appeng.api.stacks.*;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;

/** One processing pattern. Keep slot order separately from component-sensitive quantity checks. */
record Order(List<GenericStack> inputs, List<GenericStack> outputs) {
    static Order read(IPatternDetails pattern) {
        var inputs = new ArrayList<GenericStack>();
        try {
            for (var slot : pattern.getInputs()) {
                var options = slot.getPossibleInputs();
                if (options.length == 0 || slot.getMultiplier() <= 0) return null;
                var first = options[0];
                inputs.add(new GenericStack(first.what(), Math.multiplyExact(first.amount(), slot.getMultiplier())));
            }
            var outputs = pattern.getOutputs();
            if (!valid(inputs) || !valid(outputs)) return null;
            return new Order(List.copyOf(inputs), List.copyOf(outputs));
        } catch (ArithmeticException e) {
            return null;
        }
    }

    private static boolean valid(List<GenericStack> stacks) {
        return !stacks.isEmpty() && totals(stacks).values().stream().allMatch(n -> n > 0 && n <= Integer.MAX_VALUE)
                && stacks.stream().allMatch(s -> s.amount() > 0
                && (s.what() instanceof AEItemKey || s.what() instanceof AEFluidKey));
    }

    static Map<AEKey, Long> totals(List<GenericStack> stacks) {
        Map<AEKey, Long> totals = new LinkedHashMap<>();
        for (var stack : stacks) totals.merge(stack.what(), stack.amount(), Math::addExact);
        return totals;
    }

    boolean accepts(KeyCounter[] actual) {
        Map<AEKey, Long> remaining = totals(inputs);
        for (var counter : actual) for (var entry : counter) {
            long amount = entry.getLongValue();
            long expected = remaining.getOrDefault(entry.getKey(), 0L);
            if (amount < 0 || amount > expected) return false;
            if (amount == expected) remaining.remove(entry.getKey());
            else remaining.put(entry.getKey(), expected - amount);
        }
        return remaining.isEmpty();
    }

    static List<ItemStack> items(List<GenericStack> stacks) {
        var result = new ArrayList<ItemStack>();
        for (var stack : stacks) if (stack.what() instanceof AEItemKey item)
            result.add(item.toStack(Math.toIntExact(stack.amount())));
        return result;
    }

    List<FluidStack> fluids() {
        var fluids = new ArrayList<FluidStack>();
        totals(inputs).forEach((key, amount) -> {
            if (key instanceof AEFluidKey fluid) fluids.add(fluid.toStack(Math.toIntExact(amount)));
        });
        return fluids;
    }

    static GenericStack item(ItemStack stack) {
        return new GenericStack(AEItemKey.of(stack), stack.getCount());
    }

    static GenericStack fluid(FluidStack stack) {
        return new GenericStack(AEFluidKey.of(stack), stack.getAmount());
    }

    boolean produces(ItemStack... results) {
        var actual = new ArrayList<GenericStack>();
        for (var stack : results) if (!stack.isEmpty()) actual.add(item(stack));
        return totals(outputs).equals(totals(actual));
    }

    VirtualCraftingResult success() { return new VirtualCraftingResult(outputs); }
}
