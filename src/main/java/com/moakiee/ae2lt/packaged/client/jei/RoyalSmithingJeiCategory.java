package com.moakiee.ae2lt.packaged.client.jei;

import com.moakiee.ae2lt.packaged.recipe.RoyalSmithingRecipe;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.neoforged.fml.ModList;

record RoyalSmithingJeiCategory(IDrawable icon, IDrawable arrow) implements IRecipeCategory<RoyalSmithingRecipe> {
    private static final RecipeType<RoyalSmithingRecipe> TYPE =
            RecipeType.create("ae2ltpp", "royal_smithing", RoyalSmithingRecipe.class);

    private static Item table(String tier) {
        return BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("anvilcraft", tier + "_smithing_table"));
    }

    static void categories(IRecipeCategoryRegistration registration) {
        if (!ModList.get().isLoaded("anvilcraft")) return;
        var gui = registration.getJeiHelpers().getGuiHelper();
        registration.addRecipeCategories(new RoyalSmithingJeiCategory(
                gui.createDrawableItemLike(table("royal")), gui.getRecipeArrow()));
    }

    static void catalysts(IRecipeCatalystRegistration registration) {
        if (ModList.get().isLoaded("anvilcraft")) {
            registration.addRecipeCatalysts(TYPE, table("royal"), table("transcendence"));
        }
    }

    static void recipes(IJeiRuntime runtime) {
        var level = Minecraft.getInstance().level;
        if (level == null || !ModList.get().isLoaded("anvilcraft")) return;
        var recipes = level.getRecipeManager().getAllRecipesFor(RoyalSmithingRecipe.TYPE).stream()
                .map(holder -> holder.value()).filter(RoyalSmithingRecipe.class::isInstance)
                .map(RoyalSmithingRecipe.class::cast).toList();
        runtime.getRecipeManager().addRecipes(TYPE, recipes);
    }

    @Override public RecipeType<RoyalSmithingRecipe> getRecipeType() { return TYPE; }
    @Override public Component getTitle() { return Component.translatable("ae2ltpp.jei.royal_smithing.title"); }
    @Override public IDrawable getIcon() { return icon; }
    @Override public int getWidth() { return 154; }
    @Override public int getHeight() { return 58; }

    @Override
    public void setRecipe(IRecipeLayoutBuilder builder, RoyalSmithingRecipe recipe, IFocusGroup focuses) {
        builder.addSlot(RecipeIngredientRole.CATALYST, 19, 4).setStandardSlotBackground().addIngredients(recipe.template());
        builder.addSlot(RecipeIngredientRole.INPUT, 45, 4).setStandardSlotBackground().addIngredients(recipe.base());
        builder.addSlot(RecipeIngredientRole.INPUT, 63, 4).setStandardSlotBackground().addIngredients(recipe.addition());
        builder.addSlot(RecipeIngredientRole.OUTPUT, 119, 4).setStandardSlotBackground().addItemStack(recipe.result());
    }

    @Override
    public void draw(RoyalSmithingRecipe recipe, IRecipeSlotsView slots, GuiGraphics graphics, double mx, double my) {
        arrow.draw(graphics, 87, 4);
        graphics.drawWordWrap(Minecraft.getInstance().font, Component.translatable("ae2ltpp.jei.royal_smithing.help"),
                3, 27, 148, 0x444444);
    }
}
