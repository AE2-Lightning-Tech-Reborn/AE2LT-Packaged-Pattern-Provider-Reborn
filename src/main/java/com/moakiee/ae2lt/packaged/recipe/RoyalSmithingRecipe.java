package com.moakiee.ae2lt.packaged.recipe;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

/** A separate type keeps these upgrades out of vanilla smithing and generic smithing automation. */
public record RoyalSmithingRecipe(Ingredient template, Ingredient base, Ingredient addition, ItemStack result)
        implements SmithingRecipe {
    public static final RecipeType<SmithingRecipe> TYPE = RecipeType.simple(
            ResourceLocation.parse("ae2ltpp:royal_smithing"));
    private static final Serializer SERIALIZER = new Serializer();

    public static void register(IEventBus bus) {
        var types = DeferredRegister.create(Registries.RECIPE_TYPE, "ae2ltpp");
        var serializers = DeferredRegister.create(Registries.RECIPE_SERIALIZER, "ae2ltpp");
        types.register("royal_smithing", () -> TYPE);
        serializers.register("royal_smithing", () -> SERIALIZER);
        types.register(bus);
        serializers.register(bus);
    }

    // Royal and Transcendence share the vanilla three slots. Preserve ordinary recipe precedence.
    public static List<RecipeHolder<SmithingRecipe>> matches(Level level, SmithingRecipeInput input,
            List<RecipeHolder<SmithingRecipe>> ordinary) {
        return ordinary.isEmpty() ? level.getRecipeManager().getRecipesFor(TYPE, input, level) : ordinary;
    }

    @Override public RecipeType<?> getType() { return TYPE; }
    @Override public RecipeSerializer<?> getSerializer() { return SERIALIZER; }
    @Override public NonNullList<Ingredient> getIngredients() {
        return NonNullList.of(Ingredient.EMPTY, template, base, addition);
    }

    @Override public boolean isTemplateIngredient(ItemStack stack) { return template.test(stack); }
    @Override public boolean isBaseIngredient(ItemStack stack) { return base.test(stack); }
    @Override public boolean isAdditionIngredient(ItemStack stack) { return addition.test(stack); }
    @Override public ItemStack getResultItem(HolderLookup.Provider registries) { return result; }

    @Override
    public boolean matches(SmithingRecipeInput input, Level level) {
        return template.test(input.template()) && base.test(input.base()) && addition.test(input.addition());
    }

    @Override
    public ItemStack assemble(SmithingRecipeInput input, HolderLookup.Provider registries) {
        var upgraded = input.base().transmuteCopy(result.getItem(), result.getCount());
        upgraded.applyComponents(result.getComponentsPatch());
        return upgraded;
    }

    private static final class Serializer implements RecipeSerializer<RoyalSmithingRecipe> {
        private static final MapCodec<RoyalSmithingRecipe> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Ingredient.CODEC_NONEMPTY.fieldOf("template").forGetter(RoyalSmithingRecipe::template),
                Ingredient.CODEC_NONEMPTY.fieldOf("base").forGetter(RoyalSmithingRecipe::base),
                Ingredient.CODEC_NONEMPTY.fieldOf("addition").forGetter(RoyalSmithingRecipe::addition),
                ItemStack.STRICT_CODEC.fieldOf("result").forGetter(RoyalSmithingRecipe::result)
        ).apply(i, RoyalSmithingRecipe::new));
        private static final StreamCodec<RegistryFriendlyByteBuf, RoyalSmithingRecipe> STREAM_CODEC = StreamCodec.composite(
                Ingredient.CONTENTS_STREAM_CODEC, RoyalSmithingRecipe::template,
                Ingredient.CONTENTS_STREAM_CODEC, RoyalSmithingRecipe::base,
                Ingredient.CONTENTS_STREAM_CODEC, RoyalSmithingRecipe::addition,
                ItemStack.STREAM_CODEC, RoyalSmithingRecipe::result, RoyalSmithingRecipe::new);

        @Override public MapCodec<RoyalSmithingRecipe> codec() { return CODEC; }
        @Override public StreamCodec<RegistryFriendlyByteBuf, RoyalSmithingRecipe> streamCodec() { return STREAM_CODEC; }
    }
}
