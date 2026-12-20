package com.moakiee.ae2lt.packaged.recipe;

import java.util.function.Supplier;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.registries.DeferredRegister;

public final class CoreUpgradeRecipes {
    private static final DeferredRegister<RecipeType<?>> TYPES = DeferredRegister.create(Registries.RECIPE_TYPE, "ae2ltpp");
    private static final DeferredRegister<RecipeSerializer<?>> SERIALIZERS = DeferredRegister.create(Registries.RECIPE_SERIALIZER, "ae2ltpp");
    public static final Supplier<RecipeType<CoreUpgradeRecipe>> TYPE = TYPES.register("core_upgrade", () -> new RecipeType<>() {
        @Override public String toString() { return "ae2ltpp:core_upgrade"; }
    });
    public static final Supplier<RecipeSerializer<CoreUpgradeRecipe>> SERIALIZER = SERIALIZERS.register(
            "core_upgrade", () -> new RecipeSerializer<>(
                    CoreUpgradeRecipe.CODEC, ByteBufCodecs.fromCodecWithRegistries(CoreUpgradeRecipe.CODEC.codec())
            )
    );

    private CoreUpgradeRecipes() {}

    public static void register(IEventBus bus) {
        TYPES.register(bus);
        SERIALIZERS.register(bus);
        NeoForge.EVENT_BUS.addListener((OnDatapackSyncEvent event) -> event.sendRecipes(TYPE.get()));
    }
}
