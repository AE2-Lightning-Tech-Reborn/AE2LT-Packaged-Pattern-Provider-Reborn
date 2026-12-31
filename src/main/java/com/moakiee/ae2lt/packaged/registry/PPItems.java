package com.moakiee.ae2lt.packaged.registry;

import java.util.LinkedHashSet;
import java.util.Set;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

import com.moakiee.ae2lt.packaged.AE2LTPackagedProvider;
import com.moakiee.ae2lt.packaged.item.AdapterIds;
import com.moakiee.ae2lt.packaged.item.MultiblockAdapterItem;
import com.moakiee.ae2lt.packaged.item.OverflowParcelItem;
import com.moakiee.ae2lt.packaged.item.ResonantPackagedCoreItem;

public final class PPItems {
    public static final DeferredRegister.Items ITEMS =
            DeferredRegister.createItems(AE2LTPackagedProvider.MODID);

    // ===== Packaged cores (1 per slot, max-stack 1) =====
    //
    // Each provider holds exactly one core and is locked to that machine family.
    // EC tiers form a covers-down chain (ultimate ⊇ elite ⊇ advanced ⊇ basic) so
    // higher cores work on lower tables, matching the user's "向下兼容" requirement.

    public static final DeferredItem<MultiblockAdapterItem> AA_RECONSTRUCTOR_ADAPTER =
            registerPackagedCore("aa_reconstructor_packaged_core",
                    AdapterIds.AA_RECONSTRUCTOR,
                    Set.of(AdapterIds.AA_RECONSTRUCTOR));

    public static final DeferredItem<MultiblockAdapterItem> AA_EMPOWERER_ADAPTER =
            registerPackagedCore("aa_empowerer_packaged_core",
                    AdapterIds.AA_EMPOWERER,
                    Set.of(AdapterIds.AA_EMPOWERER));

    public static final DeferredItem<MultiblockAdapterItem> ARS_APPARATUS_ADAPTER =
            registerPackagedCore("ars_apparatus_packaged_core",
                    AdapterIds.ARS_APPARATUS,
                    Set.of(AdapterIds.ARS_APPARATUS));

    public static final DeferredItem<MultiblockAdapterItem> NATURES_AURA_ALTAR_ADAPTER =
            registerPackagedCore("naturesaura_altar_packaged_core",
                    AdapterIds.NATURES_AURA_ALTAR, Set.of(AdapterIds.NATURES_AURA_ALTAR));

    public static final DeferredItem<MultiblockAdapterItem> NATURES_AURA_TREE_ADAPTER =
            registerPackagedCore("naturesaura_tree_ritual_packaged_core",
                    AdapterIds.NATURES_AURA_TREE, Set.of(AdapterIds.NATURES_AURA_TREE));

    public static final DeferredItem<MultiblockAdapterItem> NATURES_AURA_OFFERING_ADAPTER =
            registerPackagedCore("naturesaura_offering_packaged_core",
                    AdapterIds.NATURES_AURA_OFFERING, Set.of(AdapterIds.NATURES_AURA_OFFERING));

    public static final DeferredItem<MultiblockAdapterItem> ARS_IMBUEMENT_ADAPTER =
            registerPackagedCore("ars_imbuement_packaged_core",
                    AdapterIds.ARS_IMBUEMENT,
                    Set.of(AdapterIds.ARS_IMBUEMENT));

    public static final DeferredItem<MultiblockAdapterItem> ARS_SCRIBES_ADAPTER =
            registerPackagedCore("ars_scribes_packaged_core", AdapterIds.ARS_SCRIBES, Set.of(AdapterIds.ARS_SCRIBES));

    public static final DeferredItem<MultiblockAdapterItem> ARS_RITUAL_ADAPTER =
            registerPackagedCore("ars_ritual_brazier_packaged_core",
                    AdapterIds.ARS_RITUAL, Set.of(AdapterIds.ARS_RITUAL));

    public static final DeferredItem<MultiblockAdapterItem> DE_FUSION_ADAPTER =
            registerPackagedCore("de_fusion_packaged_core",
                    AdapterIds.DE_FUSION,
                    Set.of(AdapterIds.DE_FUSION));

    public static final DeferredItem<MultiblockAdapterItem> EC_BASIC_ADAPTER =
            registerPackagedCore("ec_basic_table_packaged_core",
                    AdapterIds.EC_BASIC,
                    Set.of(AdapterIds.EC_BASIC));

    public static final DeferredItem<MultiblockAdapterItem> EC_ADVANCED_ADAPTER =
            registerPackagedCore("ec_advanced_table_packaged_core",
                    AdapterIds.EC_ADVANCED,
                    chain(AdapterIds.EC_BASIC, AdapterIds.EC_ADVANCED));

    public static final DeferredItem<MultiblockAdapterItem> EC_ELITE_ADAPTER =
            registerPackagedCore("ec_elite_table_packaged_core",
                    AdapterIds.EC_ELITE,
                    chain(AdapterIds.EC_BASIC, AdapterIds.EC_ADVANCED, AdapterIds.EC_ELITE));

    public static final DeferredItem<MultiblockAdapterItem> EC_ULTIMATE_ADAPTER =
            registerPackagedCore("ec_ultimate_table_packaged_core",
                    AdapterIds.EC_ULTIMATE,
                    chain(AdapterIds.EC_BASIC, AdapterIds.EC_ADVANCED,
                            AdapterIds.EC_ELITE, AdapterIds.EC_ULTIMATE));

    public static final DeferredItem<MultiblockAdapterItem> EC_ENDER_CRAFTER_ADAPTER =
            registerPackagedCore("ec_ender_crafter_packaged_core",
                    AdapterIds.EC_ENDER,
                    Set.of(AdapterIds.EC_ENDER));

    public static final DeferredItem<MultiblockAdapterItem> EC_FLUX_CRAFTER_ADAPTER =
            registerPackagedCore("ec_flux_crafter_packaged_core",
                    AdapterIds.EC_FLUX,
                    Set.of(AdapterIds.EC_FLUX));

    public static final DeferredItem<MultiblockAdapterItem> EC_COMBINATION_ADAPTER =
            registerPackagedCore("ec_combination_packaged_core",
                    AdapterIds.EC_COMBINATION,
                    Set.of(AdapterIds.EC_COMBINATION));

    public static final DeferredItem<MultiblockAdapterItem> MA_AWAKENING_ADAPTER =
            registerPackagedCore("ma_awakening_altar_packaged_core",
                    AdapterIds.MA_AWAKENING,
                    Set.of(AdapterIds.MA_AWAKENING));

    public static final DeferredItem<MultiblockAdapterItem> MA_INFUSION_ADAPTER =
            registerPackagedCore("ma_infusion_altar_packaged_core",
                    AdapterIds.MA_INFUSION,
                    Set.of(AdapterIds.MA_INFUSION));

    public static final DeferredItem<MultiblockAdapterItem> MALUM_SPIRIT_FOCUSING_ADAPTER =
            registerPackagedCore("malum_spirit_focusing_packaged_core",
                    AdapterIds.MALUM_SPIRIT_FOCUSING,
                    Set.of(AdapterIds.MALUM_SPIRIT_FOCUSING));

    public static final DeferredItem<MultiblockAdapterItem> MALUM_SPIRIT_INFUSION_ADAPTER =
            registerPackagedCore("malum_spirit_infusion_packaged_core",
                    AdapterIds.MALUM_SPIRIT_INFUSION,
                    Set.of(AdapterIds.MALUM_SPIRIT_INFUSION));

    public static final DeferredItem<MultiblockAdapterItem> OCCULTISM_RITUAL_ADAPTER =
            registerPackagedCore("occultism_ritual_packaged_core",
                    AdapterIds.OCCULTISM_RITUAL,
                    Set.of(AdapterIds.OCCULTISM_RITUAL));

    public static final DeferredItem<MultiblockAdapterItem> OCCULTISM_SPIRIT_FIRE_ADAPTER =
            registerPackagedCore("occultism_spirit_fire_packaged_core",
                    AdapterIds.OCCULTISM_SPIRIT_FIRE,
                    Set.of(AdapterIds.OCCULTISM_SPIRIT_FIRE));

    public static final DeferredItem<MultiblockAdapterItem> MEKMM_ADAPTER =
            registerPackagedCore("mekmm_packaged_core",
                    AdapterIds.MEKMM,
                    Set.of(AdapterIds.MEKMM));

    public static final DeferredItem<MultiblockAdapterItem> BOTANIA_PETAL_APOTHECARY_ADAPTER =
            registerPackagedCore("botania_petal_apothecary_packaged_core",
                    AdapterIds.BOTANIA_PETAL_APOTHECARY,
                    Set.of(AdapterIds.BOTANIA_PETAL_APOTHECARY));

    public static final DeferredItem<MultiblockAdapterItem> BOTANIA_MANA_POOL_ADAPTER =
            registerPackagedCore("botania_mana_pool_packaged_core",
                    AdapterIds.BOTANIA_MANA_POOL,
                    Set.of(AdapterIds.BOTANIA_MANA_POOL));

    public static final DeferredItem<MultiblockAdapterItem> BOTANIA_ALFHEIM_PORTAL_ADAPTER =
            registerPackagedCore("botania_alfheim_portal_packaged_core",
                    AdapterIds.BOTANIA_ALFHEIM_PORTAL,
                    Set.of(AdapterIds.BOTANIA_ALFHEIM_PORTAL));

    public static final DeferredItem<MultiblockAdapterItem> BOTANIA_TERRA_PLATE_ADAPTER =
            registerPackagedCore("botania_terra_plate_packaged_core",
                    AdapterIds.BOTANIA_TERRA_PLATE,
                    Set.of(AdapterIds.BOTANIA_TERRA_PLATE));

    public static final DeferredItem<MultiblockAdapterItem> BOTANIA_RUNIC_ALTAR_ADAPTER =
            registerPackagedCore("botania_runic_altar_packaged_core",
                    AdapterIds.BOTANIA_RUNIC_ALTAR,
                    Set.of(AdapterIds.BOTANIA_RUNIC_ALTAR));

    public static final DeferredItem<MultiblockAdapterItem> AVARITIA_SCULK_TABLE_ADAPTER =
            registerPackagedCore("avaritia_sculk_table_packaged_core",
                    AdapterIds.AVARITIA_SCULK_TABLE,
                    Set.of(AdapterIds.AVARITIA_SCULK_TABLE));

    public static final DeferredItem<MultiblockAdapterItem> AVARITIA_NETHER_TABLE_ADAPTER =
            registerPackagedCore("avaritia_nether_table_packaged_core",
                    AdapterIds.AVARITIA_NETHER_TABLE,
                    chain(AdapterIds.AVARITIA_SCULK_TABLE, AdapterIds.AVARITIA_NETHER_TABLE));

    public static final DeferredItem<MultiblockAdapterItem> AVARITIA_END_TABLE_ADAPTER =
            registerPackagedCore("avaritia_end_table_packaged_core",
                    AdapterIds.AVARITIA_END_TABLE,
                    chain(AdapterIds.AVARITIA_SCULK_TABLE, AdapterIds.AVARITIA_NETHER_TABLE,
                            AdapterIds.AVARITIA_END_TABLE));

    public static final DeferredItem<MultiblockAdapterItem> AVARITIA_EXTREME_TABLE_ADAPTER =
            registerPackagedCore("avaritia_extreme_table_packaged_core",
                    AdapterIds.AVARITIA_EXTREME_TABLE,
                    chain(AdapterIds.AVARITIA_SCULK_TABLE, AdapterIds.AVARITIA_NETHER_TABLE,
                            AdapterIds.AVARITIA_END_TABLE, AdapterIds.AVARITIA_EXTREME_TABLE));

    public static final DeferredItem<MultiblockAdapterItem> AVARITIA_EXTREME_SMITHING_ADAPTER =
            registerPackagedCore("avaritia_extreme_smithing_packaged_core",
                    AdapterIds.AVARITIA_EXTREME_SMITHING,
                    Set.of(AdapterIds.AVARITIA_EXTREME_SMITHING));

    // ===== Astral Sorcery =====

    public static final DeferredItem<MultiblockAdapterItem> ASTRAL_ILLUMINATION_ADAPTER =
            registerPackagedCore("astral_illumination_packaged_core", AdapterIds.ASTRAL_ILLUMINATION,
                    Set.of(AdapterIds.ASTRAL_ILLUMINATION));

    public static final DeferredItem<MultiblockAdapterItem> ASTRAL_RESONANCE_ADAPTER =
            registerPackagedCore("astral_resonance_packaged_core", AdapterIds.ASTRAL_RESONANCE,
                    Set.of(AdapterIds.ASTRAL_ILLUMINATION, AdapterIds.ASTRAL_RESONANCE));

    public static final DeferredItem<MultiblockAdapterItem> ASTRAL_LUMINANCE_ADAPTER =
            registerPackagedCore("astral_luminance_packaged_core", AdapterIds.ASTRAL_LUMINANCE,
                    Set.of(AdapterIds.ASTRAL_ILLUMINATION, AdapterIds.ASTRAL_RESONANCE, AdapterIds.ASTRAL_LUMINANCE));

    public static final DeferredItem<MultiblockAdapterItem> ASTRAL_RADIANCE_ADAPTER =
            registerPackagedCore("astral_radiance_packaged_core", AdapterIds.ASTRAL_RADIANCE,
                    Set.of(AdapterIds.ASTRAL_ILLUMINATION, AdapterIds.ASTRAL_RESONANCE, AdapterIds.ASTRAL_LUMINANCE, AdapterIds.ASTRAL_RADIANCE));

    public static final DeferredItem<MultiblockAdapterItem> ASTRAL_INFUSER_ADAPTER =
            registerPackagedCore("astral_infuser_packaged_core", AdapterIds.ASTRAL_INFUSER,
                    Set.of(AdapterIds.ASTRAL_INFUSER));

    public static final DeferredItem<MultiblockAdapterItem> CHISELING_ADAPTER =
            registerPackagedCore("chiseling_packaged_core", AdapterIds.CHISELING, Set.of(AdapterIds.CHISELING));

    public static final DeferredItem<MultiblockAdapterItem> APOTHIC_INFUSION_ADAPTER =
            registerPackagedCore("apothic_infusion_packaged_core", AdapterIds.APOTHIC_INFUSION, Set.of(AdapterIds.APOTHIC_INFUSION));

    public static final DeferredItem<MultiblockAdapterItem> MAID_ALTAR_ADAPTER =
            registerPackagedCore("maid_altar_packaged_core", AdapterIds.MAID_ALTAR, Set.of(AdapterIds.MAID_ALTAR));

    public static final DeferredItem<MultiblockAdapterItem> FA_FORGE_ADAPTER =
            registerPackagedCore("fa_hephaestus_forge_packaged_core", AdapterIds.FA_FORGE, Set.of(AdapterIds.FA_FORGE));
    public static final DeferredItem<MultiblockAdapterItem> FA_CLIBANO_ADAPTER =
            registerPackagedCore("fa_clibano_packaged_core", AdapterIds.FA_CLIBANO, Set.of(AdapterIds.FA_CLIBANO));
    public static final DeferredItem<MultiblockAdapterItem> FA_BLACK_HOLE_ADAPTER =
            registerPackagedCore("fa_black_hole_packaged_core", AdapterIds.FA_BLACK_HOLE, Set.of(AdapterIds.FA_BLACK_HOLE));
    public static final DeferredItem<MultiblockAdapterItem> RESONANT_ADAPTER =
            registerPackagedCore("resonant_packaged_core", AdapterIds.RESONANT, Set.of(AdapterIds.RESONANT));

    public static final DeferredItem<MultiblockAdapterItem> FD_COOKING_POT_ADAPTER =
            registerPackagedCore("fd_cooking_pot_packaged_core", AdapterIds.FD_COOKING_POT, Set.of(AdapterIds.FD_COOKING_POT));
    public static final DeferredItem<MultiblockAdapterItem> AD_COOKING_POT_ADAPTER =
            registerPackagedCore("ad_extreme_cooking_pot_packaged_core", AdapterIds.AD_COOKING_POT,
                    Set.of(AdapterIds.FD_COOKING_POT, AdapterIds.AD_COOKING_POT));

    public static final DeferredItem<MultiblockAdapterItem> ANVILCRAFT_WORKSTATION =
            net.neoforged.fml.ModList.get().isLoaded("anvilcraft")
                    ? registerPackagedCore("anvilcraft_workstation_packaged_core", AdapterIds.ANVILCRAFT_WORKSTATION, Set.of(AdapterIds.ANVILCRAFT_WORKSTATION))
                    : null;

    public static final DeferredItem<MultiblockAdapterItem> ANVILCRAFT_HAMMER =
            net.neoforged.fml.ModList.get().isLoaded("anvilcraft")
                    ? registerPackagedCore("anvilcraft_hammer_packaged_core", AdapterIds.ANVILCRAFT_HAMMER, Set.of(AdapterIds.ANVILCRAFT_HAMMER))
                    : null;

    public static final DeferredItem<MultiblockAdapterItem> ANVILCRAFT_GIANT =
            net.neoforged.fml.ModList.get().isLoaded("anvilcraft")
                    ? registerPackagedCore("anvilcraft_giant_packaged_core", AdapterIds.ANVILCRAFT_GIANT, Set.of(AdapterIds.ANVILCRAFT_GIANT))
                    : null;

    // ===== Crafting intermediates =====

    /** Generic crafting base for the per-machine packaged cores. */
    public static final DeferredItem<Item> BASIC_PACKAGED_CORE =
            ITEMS.registerSimpleItem("basic_packaged_core", new Item.Properties());

    /** Recoverable overflow container dropped when dismantling exceeds the loose-stack budget. */
    public static final DeferredItem<OverflowParcelItem> OVERFLOW_PARCEL =
            ITEMS.register("overflow_parcel", () -> new OverflowParcelItem(new Item.Properties().stacksTo(1)));

    private PPItems() {
    }

    private static DeferredItem<MultiblockAdapterItem> registerPackagedCore(
            String name,
            ResourceLocation primaryId,
            Set<ResourceLocation> coveredIds) {
        return ITEMS.register(name,
                () -> primaryId.equals(AdapterIds.RESONANT)
                        ? new ResonantPackagedCoreItem(new Item.Properties().stacksTo(1))
                        : new MultiblockAdapterItem(
                        new Item.Properties().stacksTo(1),
                        primaryId,
                        coveredIds));
    }

    /** Build an insertion-ordered set (deterministic NBT-stable ordering). */
    private static Set<ResourceLocation> chain(ResourceLocation... ids) {
        var set = new LinkedHashSet<ResourceLocation>(ids.length);
        for (var id : ids) {
            set.add(id);
        }
        return set;
    }
}
