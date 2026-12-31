package com.moakiee.ae2lt.packaged.logic.multiblock.botania;

import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchExecutor;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapterRegistry;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ReturnMode;
import com.moakiee.ae2lt.packaged.registry.PPBlocks;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("ae2ltpp")
@PrefixGameTestTemplate(false)
public final class BotaniaMachineGameTests {
    private static ResourceLocation id(String name) {
        return ResourceLocation.fromNamespaceAndPath("botania", name);
    }

    private static boolean revived() {
        return BuiltInRegistries.BLOCK.containsKey(id("terra_plate"));
    }

    private static GenericStack item(String name, int count) {
        var item = BuiltInRegistries.ITEM.get(id(name));
        if (item == Items.AIR) throw new IllegalArgumentException(name);
        return new GenericStack(AEItemKey.of(item), count);
    }

    private static IPatternDetails pattern(GameTestHelper h, List<GenericStack> inputs, List<GenericStack> outputs) {
        return PatternDetailsHelper.decodePattern(PatternDetailsHelper.encodeProcessingPattern(inputs, outputs), h.getLevel());
    }

    private static KeyCounter[] counters(List<GenericStack> inputs) {
        return inputs.stream().map(stack -> {
            var counter = new KeyCounter();
            counter.add(stack.what(), stack.amount());
            return counter;
        }).toArray(KeyCounter[]::new);
    }

    private record Machine(BlockPos pos, BlockEntity tile, MultiblockAdapter adapter,
                           PackagedPatternProviderBlockEntity provider) {}

    private static Machine place(GameTestHelper h, String name, Class<?> expected) {
        var level = h.getLevel();
        var pos = h.absolutePos(new BlockPos(5, 3, 5));
        var block = BuiltInRegistries.BLOCK.get(id(name));
        h.assertTrue(block != Blocks.AIR, "Missing block " + name);
        level.setBlockAndUpdate(pos, block.defaultBlockState());
        level.setBlockAndUpdate(pos.west(), PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        var provider = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos.west());
        provider.setReturnMode(ReturnMode.AUTO);
        var tile = level.getBlockEntity(pos);
        var adapter = MultiblockAdapterRegistry.find(level, pos, tile);
        h.assertTrue(expected.isInstance(adapter), "Discovery failed for " + name);
        return new Machine(pos, tile, adapter, provider);
    }

    private static void virtual(GameTestHelper h, Machine machine, List<GenericStack> inputs,
                                GenericStack output, List<GenericStack> expected) {
        var level = h.getLevel();
        var pattern = pattern(h, inputs, List.of(output));
        var adapter = (VirtualCraftingAdapter) machine.adapter;
        var binding = adapter.bind(level, machine.pos, pattern);
        h.assertTrue(binding != null, "Missing binding for " + output);
        var plan = adapter.planVirtualWithBinding(level, machine.pos, pattern, counters(inputs), binding.handle(), null);
        h.assertTrue(plan != null && plan.commit().apply(ignored -> {}) && plan.outputs().equals(expected),
                "Wrong virtual result for " + output);
    }

    @GameTest(template = "resonant_test")
    public static void coreRecipesUseInstalledItems(GameTestHelper h) {
        for (var machine : List.of("runic_altar", "terra_plate", "petal_apothecary", "alfheim_portal", "mana_pool")) {
            var variant = !revived() && (machine.equals("runic_altar") || machine.equals("terra_plate"));
            var path = "packaged_core/" + (variant ? "botania_snapshot/" : "") + "botania_" + machine + "_packaged_core";
            var holder = h.getLevel().getRecipeManager().byKey(ResourceLocation.fromNamespaceAndPath("ae2ltpp", path));
            h.assertTrue(holder.isPresent(), "Missing recipe " + path);
            for (var ingredient : holder.orElseThrow().value().getIngredients()) {
                h.assertTrue(ingredient.getItems().length > 0, "Missing ingredient for " + path);
            }
        }
        h.succeed();
    }

    @GameTest(template = "resonant_test")
    public static void poolChargesMana(GameTestHelper h) {
        var pool = place(h, "mana_pool", ManaPoolAdapter.class);
        // Revived sets the pool capacity in its first server tick.
        h.runAfterDelay(2, () -> {
            charge(pool, 7000);
            h.assertTrue(BotaniaReflection.manaPoolCurrentMana(pool.tile) == 7000, "Pool not charged");
            var output = item("manasteel_ingot", 2);
            virtual(h, pool, List.of(new GenericStack(AEItemKey.of(Items.IRON_INGOT), 2)), output, List.of(output));
            h.assertTrue(BotaniaReflection.manaPoolCurrentMana(pool.tile) == 1000, "Wrong mana charge");
            h.succeed();
        });
    }

    @GameTest(template = "resonant_test")
    public static void apothecaryReturnsBucket(GameTestHelper h) {
        var basin = place(h, revived() ? "apothecary_default" : "petal_apothecary", PetalApothecaryAdapter.class);
        var inputs = List.of(item(revived() ? "white_petal" : "white_mystical_petal", 4),
                new GenericStack(AEItemKey.of(Items.WHEAT_SEEDS), 1), new GenericStack(AEItemKey.of(Items.WATER_BUCKET), 1));
        var output = item("pure_daisy", 1);
        virtual(h, basin, inputs, output, List.of(output, new GenericStack(AEItemKey.of(Items.BUCKET), 1)));
        h.succeed();
    }

    @GameTest(template = "resonant_test")
    public static void portalChecksOpenState(GameTestHelper h) throws Exception {
        var portal = place(h, revived() ? "alfheim_portal" : "elven_gateway_core", AlfheimPortalAdapter.class);
        h.assertTrue(!portal.adapter.canDispatch(h.getLevel(), portal.pos, null), "Closed portal accepted a trade");
        var ticks = portal.tile.getClass().getDeclaredField("ticksOpen");
        ticks.setAccessible(true);
        ticks.setInt(portal.tile, 50);
        var output = item("elementium_ingot", 1);
        virtual(h, portal, List.of(item("manasteel_ingot", 2)), output, List.of(output));
        h.succeed();
    }

    private static void dispatch(GameTestHelper h, Machine m, List<GenericStack> inputs, List<GenericStack> outputs) {
        var level = h.getLevel();
        var pattern = pattern(h, inputs, outputs);
        var binding = m.adapter.bind(level, m.pos, pattern);
        h.assertTrue(binding != null && m.adapter.canDispatch(level, m.pos, binding.handle()), "Cannot start " + outputs);
        var plan = m.adapter.planWithBinding(level, m.pos, pattern, counters(inputs), binding.handle(), null, m.provider);
        h.assertTrue(DispatchExecutor.execute(plan, null, ignored -> {}).success(), "Failed to dispatch " + inputs);
        h.assertTrue(!m.adapter.canDispatch(level, m.pos, binding.handle()), "Busy machine accepted another craft");
    }

    private static void collect(GameTestHelper h, Machine m, List<GenericStack> outputs) {
        var filter = new AllowedOutputFilter();
        outputs.forEach(stack -> filter.allowStrict(stack.what()));
        var actual = m.adapter.extractOutputs(h.getLevel(), m.pos, filter, null, m.provider);
        h.assertTrue(actual.size() == outputs.size() && actual.containsAll(outputs), "Unexpected outputs " + actual);
        h.assertTrue(m.adapter.extractOutputs(h.getLevel(), m.pos, filter, null, m.provider).isEmpty(), "Duplicate output");
        h.succeed();
    }

    private static void charge(Machine machine, int mana) {
        try {
            machine.tile.getClass().getMethod("receiveMana", int.class).invoke(machine.tile, mana);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @GameTest(template = "resonant_test")
    public static void altarReturnsRunesOnce(GameTestHelper h) {
        var altar = place(h, "runic_altar", RunicAltarAdapter.class);
        var prefix = revived() ? "rune_" : "rune_of_";
        var winter = item(prefix + "winter", 1);
        var water = item(prefix + "water", 1);
        var envy = item(prefix + "envy", 1);
        var inputs = List.of(item("mana_diamond", 2), winter, water, item(revived() ? "quartz_mana" : "mana_quartz", 1),
                item("livingrock", 1));
        var outputs = List.of(envy, winter, water);
        h.assertTrue(altar.adapter.bind(h.getLevel(), altar.pos, pattern(h, inputs, List.of(envy))) == null,
                "Missing returned runes should prevent binding");
        dispatch(h, altar, inputs, outputs);
        h.runAfterDelay(5, () -> {
            h.assertTrue(BotaniaReflection.altarManaToGet(altar.tile) == 12000, "Native altar did not start");
            charge(altar, 12000);
            collect(h, altar, outputs);
        });
    }

    @GameTest(template = "resonant_test")
    public static void plateReturnsTerrasteel(GameTestHelper h) {
        var plate = place(h, revived() ? "terra_plate" : "terrestrial_agglomeration_plate", TerraPlateAdapter.class);
        var rock = BuiltInRegistries.BLOCK.get(id("livingrock"));
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                var base = (x == 0) == (z == 0) ? rock : Blocks.LAPIS_BLOCK;
                h.getLevel().setBlockAndUpdate(plate.pos.offset(x, -1, z), base.defaultBlockState());
            }
        }
        var inputs = List.of(item("manasteel_ingot", 1), item("mana_pearl", 1), item("mana_diamond", 1));
        var outputs = List.of(item("terrasteel_ingot", 1));
        dispatch(h, plate, inputs, outputs);
        h.runAfterDelay(5, () -> {
            h.assertTrue(!BotaniaReflection.terraIsIdle(plate.tile), "Plate did not start");
            charge(plate, 500000);
            h.runAfterDelay(12, () -> collect(h, plate, outputs));
        });
    }
}
