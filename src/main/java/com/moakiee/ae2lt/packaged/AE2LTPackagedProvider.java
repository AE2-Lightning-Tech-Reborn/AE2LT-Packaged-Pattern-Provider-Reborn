package com.moakiee.ae2lt.packaged;

import org.slf4j.Logger;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;

import appeng.api.AECapabilities;
import appeng.api.networking.IInWorldGridNodeHost;
import appeng.api.upgrades.Upgrades;
import appeng.blockentity.AEBaseBlockEntity;

import com.moakiee.ae2lt.packaged.blockentity.ExtendedPackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.blockentity.WirelessPackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.item.AdapterIds;
import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic;
import com.moakiee.ae2lt.packaged.logic.multiblock.AdapterRegistration;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapterRegistry;
import com.moakiee.ae2lt.packaged.logic.multiblock.avaritia.AvaritiaExtremeSmithingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.avaritia.AvaritiaTableAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.botania.AlfheimPortalAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.botania.ManaPoolAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.botania.PetalApothecaryAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.botania.RunicAltarAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.botania.TerraPlateAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.chisel.ChippedWorkbenchAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.chisel.HandheldChiselAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.de.DraconicFusionCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.ec.ExtendedCraftingCombinationAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.ec.ExtendedCraftingEnderCrafterAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.ec.ExtendedCraftingFluxCrafterAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.ec.ExtendedCraftingTableAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.ma.AwakeningAltarAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.ma.InfusionAltarAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.malum.MalumSpiritFocusingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.malum.MalumSpiritInfusionAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.occultism.OccultismRitualAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.occultism.OccultismSpiritFireAdapter;
import com.moakiee.ae2lt.packaged.network.ResonantCoreSelectPacket;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.recipe.CoreUpgradeRecipes;
import com.moakiee.ae2lt.packaged.registry.PPBlockEntities;
import com.moakiee.ae2lt.packaged.registry.PPBlocks;
import com.moakiee.ae2lt.packaged.registry.PPCreativeTabs;
import com.moakiee.ae2lt.packaged.registry.PPDataComponents;
import com.moakiee.ae2lt.packaged.registry.PPItems;
import com.moakiee.ae2lt.packaged.registry.PPMenuTypes;
import com.mojang.logging.LogUtils;

@Mod(AE2LTPackagedProvider.MODID)
public class AE2LTPackagedProvider {
    public static final String MODID = "ae2ltpp";
    private static final Logger LOGGER = LogUtils.getLogger();

    public AE2LTPackagedProvider(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.SERVER, PPConfig.SPEC);
        modEventBus.addListener(ResonantCoreSelectPacket::register);
        PPDataComponents.COMPONENTS.register(modEventBus);
        CoreUpgradeRecipes.register(modEventBus);
        PPItems.ITEMS.register(modEventBus);
        PPBlocks.BLOCKS.register(modEventBus);
        PPBlockEntities.BLOCK_ENTITY_TYPES.register(modEventBus);
        PPMenuTypes.MENU_TYPES.register(modEventBus);
        PPCreativeTabs.CREATIVE_MODE_TABS.register(modEventBus);

        modEventBus.addListener(this::commonSetup);
        modEventBus.addListener(this::registerCapabilities);
    }

    private void commonSetup(final FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            MultiblockAdapterRegistry.register(new DraconicFusionCraftingAdapter());
            MultiblockAdapterRegistry.register(new ExtendedCraftingTableAdapter());
            MultiblockAdapterRegistry.register(new ExtendedCraftingEnderCrafterAdapter());
            MultiblockAdapterRegistry.register(new ExtendedCraftingFluxCrafterAdapter());
            MultiblockAdapterRegistry.register(new ExtendedCraftingCombinationAdapter());
            MultiblockAdapterRegistry.register(new AvaritiaTableAdapter());
            MultiblockAdapterRegistry.register(new AvaritiaExtremeSmithingAdapter());
            MultiblockAdapterRegistry.register(new OccultismRitualAdapter());
            MultiblockAdapterRegistry.register(new OccultismSpiritFireAdapter());
            MultiblockAdapterRegistry.register(new InfusionAltarAdapter());
            MultiblockAdapterRegistry.register(new AwakeningAltarAdapter());
            MultiblockAdapterRegistry.register(new MalumSpiritFocusingAdapter());
            MultiblockAdapterRegistry.register(new MalumSpiritInfusionAdapter());
            MultiblockAdapterRegistry.register(new PetalApothecaryAdapter());
            MultiblockAdapterRegistry.register(new ManaPoolAdapter());
            MultiblockAdapterRegistry.register(new AlfheimPortalAdapter());
            MultiblockAdapterRegistry.register(new TerraPlateAdapter());
            MultiblockAdapterRegistry.register(new RunicAltarAdapter());

            if (ModList.get().isLoaded("chipped")) {
                MultiblockAdapterRegistry.register(new AdapterRegistration(AdapterIds.CHIPPED, 120,
                        () -> true, new ChippedWorkbenchAdapter()));
            }
            if (ModList.get().isLoaded("rechiseled")) {
                MultiblockAdapterRegistry.register(new AdapterRegistration(AdapterIds.RECHISELED, 120,
                        () -> true, new HandheldChiselAdapter(true)));
            }

            if (ModList.get().isLoaded("chisel")) {
                MultiblockAdapterRegistry.register(new AdapterRegistration(AdapterIds.CHISEL, 120,
                        () -> true, new HandheldChiselAdapter(false)));
            }

            registerProvider(PPBlocks.PACKAGED_PATTERN_PROVIDER.get(), PPBlockEntities.PACKAGED_PATTERN_PROVIDER.get(),
                    PackagedPatternProviderBlockEntity.class);
            registerProvider(PPBlocks.WIRELESS_PACKAGED_PATTERN_PROVIDER.get(),
                    PPBlockEntities.WIRELESS_PACKAGED_PATTERN_PROVIDER.get(), WirelessPackagedPatternProviderBlockEntity.class);
            registerProvider(PPBlocks.EXTENDED_PACKAGED_PATTERN_PROVIDER.get(),
                    PPBlockEntities.EXTENDED_PACKAGED_PATTERN_PROVIDER.get(), ExtendedPackagedPatternProviderBlockEntity.class);

            LOGGER.info("AE2LT Packaged Pattern Provider Reborn initialized");
        });
    }

    private static <T extends PackagedPatternProviderBlockEntity> void registerProvider(
            appeng.block.AEBaseEntityBlock<T> block,
            BlockEntityType<T> type,
            Class<T> entityClass
    ) {
        block.setBlockEntity(entityClass, type, null, StablePatternProviderBlockEntity::serverTick);
        AEBaseBlockEntity.registerBlockEntityItem(type, block.asItem());
        var cardId = Identifier.fromNamespaceAndPath("appflux", "induction_card");
        BuiltInRegistries.ITEM.getOptional(cardId).ifPresent(card ->
                Upgrades.add(card, block, 1, "group.pattern_provider.name"));
    }

    private void registerCapabilities(RegisterCapabilitiesEvent event) {
        registerGridNodeHost(event, PPBlockEntities.PACKAGED_PATTERN_PROVIDER.get());
        registerGridNodeHost(event, PPBlockEntities.WIRELESS_PACKAGED_PATTERN_PROVIDER.get());
        registerGridNodeHost(event, PPBlockEntities.EXTENDED_PACKAGED_PATTERN_PROVIDER.get());

        event.registerBlock(
                AECapabilities.GENERIC_INTERNAL_INV,
                (level, pos, state, blockEntity, context) -> {
                    if (blockEntity instanceof PackagedPatternProviderBlockEntity be
                            && be.getLogic() instanceof PackagedPatternProviderLogic logic) {
                        return logic.getPaidReturns();
                    }
                    return null;
                },
                PPBlocks.PACKAGED_PATTERN_PROVIDER.get(),
                PPBlocks.WIRELESS_PACKAGED_PATTERN_PROVIDER.get(),
                PPBlocks.EXTENDED_PACKAGED_PATTERN_PROVIDER.get());
    }

    private static void registerGridNodeHost(
            RegisterCapabilitiesEvent event,
            BlockEntityType<? extends StablePatternProviderBlockEntity> type) {
        event.registerBlockEntity(
                AECapabilities.IN_WORLD_GRID_NODE_HOST,
                type,
                (blockEntity, context) -> (IInWorldGridNodeHost) blockEntity);
    }

}
