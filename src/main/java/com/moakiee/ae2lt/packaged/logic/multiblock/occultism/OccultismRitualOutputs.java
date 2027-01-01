package com.moakiee.ae2lt.packaged.logic.multiblock.occultism;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.logic.multiblock.ReflectionSupport;
import java.util.List;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

/** JEI also marks ritual icons, summoned entities and possible mob loot as outputs. */
public final class OccultismRitualOutputs {
    private static final ResourceLocation FLAME = ResourceLocation.parse("occultism:flame_of_automation");
    private static final ResourceLocation SPIRIT_NAME = ResourceLocation.parse("occultism:spirit_name");

    private OccultismRitualOutputs() {}

    public static List<GenericStack> forPattern(Recipe<?> recipe, List<GenericStack> outputs) {
        var recipeType = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
        if (!OccultismRitualAdapter.RITUAL_RECIPE_TYPE.equals(recipeType)) {
            return outputs;
        }

        var type = OccultismRitualAccess.getRitualType(recipe);
        if (type != null && type.getNamespace().equals("occultism")) {
            switch (type.getPath()) {
                case "summon", "summon_tamed", "summon_with_chance_of_chicken",
                        "summon_with_chance_of_chicken_tamed", "summon_spirit_with_job", "summon_wild",
                        "familiar", "resurrect_familiar", "execute_command" -> {
                    // A bound book is a real product. Spawn eggs and loot previews never enter the bowl.
                    var book = outputs.stream().filter(OccultismRitualOutputs::isCallingBook).findFirst();
                    if (book.isPresent()) {
                        return List.of(book.get());
                    }
                    return automationFlame(recipe);
                }
                case "repair", "unbreakable" -> {
                    // The transformed activation item depends on the supplied tool. Leave it for manual encoding.
                    return List.of();
                }
            }
        }

        var products = outputs.stream().filter(output -> !isDisplayIcon(output)).toList();
        // Never require an additional flame alongside an item result.
        if (products.stream().anyMatch(output -> !isFlame(output))) {
            return products.stream().filter(output -> !isFlame(output)).toList();
        }
        return products.stream().limit(1).toList();
    }

    private static boolean isDisplayIcon(GenericStack output) {
        if (!(output.what() instanceof AEItemKey item)) {
            return false;
        }
        var id = item.getId();
        return id.getNamespace().equals("occultism")
                && (id.getPath().startsWith("ritual_dummy/") || id.getPath().startsWith("jei_dummy/"));
    }

    private static boolean isCallingBook(GenericStack output) {
        return output.what() instanceof AEItemKey item && item.getId().getNamespace().equals("occultism")
                && item.getId().getPath().startsWith("book_of_calling_");
    }

    private static boolean isFlame(GenericStack output) {
        return output.what() instanceof AEItemKey item && FLAME.equals(item.getId());
    }

    // Occultism 1.21.1 creates this stack in finish() but does not expose it in the JEI layout.
    @SuppressWarnings("unchecked")
    private static List<GenericStack> automationFlame(Recipe<?> recipe) {
        var dummy = ReflectionSupport.findMethodCached(recipe.getClass(), "getRitualDummy")
                .flatMap(method -> ReflectionSupport.invoke(method, recipe)).orElse(null);
        var flame = BuiltInRegistries.ITEM.getOptional(FLAME).orElse(null);
        var name = BuiltInRegistries.DATA_COMPONENT_TYPE.getOptional(SPIRIT_NAME).orElse(null);
        if (!(dummy instanceof ItemStack icon) || icon.isEmpty() || flame == null || name == null) {
            return List.of();
        }

        var stack = new ItemStack(flame);
        var id = BuiltInRegistries.ITEM.getKey(icon.getItem());
        stack.set((DataComponentType<String>) name, id.toString().replace("occultism:ritual_dummy/", ""));
        return List.of(new GenericStack(AEItemKey.of(stack), 1));
    }
}
