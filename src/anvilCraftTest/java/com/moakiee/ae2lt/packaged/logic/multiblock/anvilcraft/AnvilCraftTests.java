package com.moakiee.ae2lt.packaged.logic.multiblock.anvilcraft;

import java.util.*;

import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import dev.dubhe.anvilcraft.init.item.ModComponents;
import appeng.api.config.Actionable;
import appeng.api.storage.MEStorage;
import dev.dubhe.anvilcraft.block.AccelerationRingBlock;
import dev.dubhe.anvilcraft.block.CorruptedBeaconBlock;
import dev.dubhe.anvilcraft.item.AnvilHammerItem;
import com.moakiee.ae2lt.packaged.recipe.RoyalSmithingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.entity.item.ItemEntity;
import dev.dubhe.anvilcraft.inventory.RoyalSmithingMenu;
import dev.dubhe.anvilcraft.inventory.TranscendenceSmithingMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.SmithingMenu;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.level.GameType;
import dev.dubhe.anvilcraft.block.GiantAnvilBlock;
import dev.dubhe.anvilcraft.block.entity.SpacetimeSupercomputerBlockEntity;
import dev.dubhe.anvilcraft.recipe.multiblock.Multiblock4DRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockInput;
import appeng.core.definitions.AEBlocks;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic;
import com.moakiee.ae2lt.packaged.registry.PPBlocks;
import dev.dubhe.anvilcraft.block.LargeCauldronBlock;
import dev.dubhe.anvilcraft.block.entity.SpaceOvercompressorBlockEntity;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.*;
import com.moakiee.ae2lt.packaged.logic.PackagedCoreBootstrap;
import com.moakiee.ae2lt.packaged.registry.PPItems;
import com.moakiee.ae2lt.packaged.item.AdapterIds;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.gametest.*;

@GameTestHolder("ae2ltpp")
@PrefixGameTestTemplate(false)
public class AnvilCraftTests {
    private static GenericStack item(String id, int count) {
        var stack = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(id)), count);
        if (stack.isEmpty()) throw new AssertionError(id);
        return Order.item(stack);
    }

    private static Order order(GenericStack out, GenericStack... inputs) {
        return new Order(List.of(inputs), List.of(out));
    }

    @GameTest(template = "anvilcraft_test")
    public static void royalCoreMenus(GameTestHelper h) {
        var level = h.getLevel();
        var player = h.makeMockPlayer(GameType.SURVIVAL);
        var template = Workstations.item("royal_steel_upgrade_smithing_template", 1);
        var basic = PPItems.BASIC_PACKAGED_CORE.toStack();
        var block = Workstations.item("royal_steel_block", 1);
        var input = new SmithingRecipeInput(template, basic, block);
        h.assertTrue(level.getRecipeManager().getRecipeFor(RecipeType.SMITHING, input, level).isEmpty(), "no generic smithing");
        var recipe = level.getRecipeManager().getRecipeFor(RoyalSmithingRecipe.TYPE, input, level).orElseThrow();
        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), level.registryAccess());
        try {
            RecipeHolder.STREAM_CODEC.encode(buf, recipe);
            var synced = RecipeHolder.STREAM_CODEC.decode(buf);
            h.assertTrue(synced.value() instanceof RoyalSmithingRecipe upgrade && !upgrade.isIncomplete() && upgrade.matches(input, level)
                    && upgrade.result().is(PPItems.ANVILCRAFT_WORKSTATION.get()), "royal recipe sync");
        } finally {
            buf.release();
        }
        var vanilla = new SmithingMenu(0, player.getInventory());
        for (int i = 0; i < 3; i++) vanilla.getSlot(i).set(input.getItem(i).copy());
        h.assertTrue(!vanilla.getSlot(3).hasItem(), "vanilla cannot craft the core");
        vanilla.getSlot(0).set(new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE));
        vanilla.getSlot(1).set(new ItemStack(Items.DIAMOND_SWORD));
        vanilla.getSlot(2).set(new ItemStack(Items.NETHERITE_INGOT));
        h.assertTrue(vanilla.getSlot(3).getItem().is(Items.NETHERITE_SWORD), "ordinary upgrade still works");

        var royal = new RoyalSmithingMenu(1, player.getInventory());
        for (int i = 0; i < 3; i++) {
            h.assertTrue(royal.getSlot(i).mayPlace(input.getItem(i)), "royal accepts slot " + i);
            royal.getSlot(i).set(input.getItem(i).copy());
        }
        var output = royal.getSlot(3);
        h.assertTrue(output.getItem().is(PPItems.ANVILCRAFT_WORKSTATION.get()) && output.mayPickup(player), "royal result");
        output.onTake(player, output.remove(1));
        h.assertTrue(ItemStack.matches(template, royal.getSlot(0).getItem())
                && !royal.getSlot(1).hasItem() && !royal.getSlot(2).hasItem() && !output.hasItem(), "only template remains");

        var top = new TranscendenceSmithingMenu(2, player.getInventory(), ContainerLevelAccess.NULL);
        h.assertTrue(top.getTemplates().stream().anyMatch(t -> t.is(template.getItem())), "built-in royal template");
        top.handleTemplateSync(top.getTemplates(), List.of(), template);
        h.assertTrue(top.getSlot(0).mayPlace(basic) && top.getSlot(1).mayPlace(block), "top accepts both materials");
        top.getSlot(0).set(basic.copy());
        top.getSlot(1).set(block.copy());
        var result = top.getSlot(TranscendenceSmithingMenu.ROYAL_FROST_RESULT_SLOT);
        h.assertTrue(result.getItem().is(PPItems.ANVILCRAFT_WORKSTATION.get()) && result.mayPickup(player), "top result");
        result.onTake(player, result.remove(1));
        h.assertTrue(!top.getSlot(0).hasItem() && !top.getSlot(1).hasItem() && !result.hasItem(), "top consumes both");
        h.succeed();
    }

    @GameTest(template = "anvilcraft_test", timeoutTicks = 180)
    public static void workstationFirstCore(GameTestHelper h) {
        var level = h.getLevel();
        var source = IActionSource.empty();
        var template = item("anvilcraft:royal_steel_upgrade_smithing_template", 1);
        var basic = item("ae2ltpp:basic_packaged_core", 1);
        var block = item("anvilcraft:royal_steel_block", 1);
        var core = item("ae2ltpp:anvilcraft_workstation_packaged_core", 1);
        var craft = order(core, basic, block);
        var borrow = new Order(List.of(template, basic, block), List.of(core, template));
        h.assertTrue(Workstations.match(level, "royal_smithing_table", craft, source) == null, "template required");
        h.assertTrue(Workstations.match(level, "royal_smithing_table", borrow, source) != null, "template returned");
        h.assertTrue(Workstations.match(level, "transcendence_smithing_table", craft, source) != null, "built-in template");
        h.assertTrue(Workstations.match(level, "transcendence_smithing_table",
                order(core, basic, item("anvilcraft:royal_steel_ingot", 1)), source) == null, "block required");
        for (String tier : List.of("ember", "frost")) {
            h.assertTrue(Workstations.match(level, tier + "_smithing_table", borrow, source) == null, "specialty table " + tier);
        }
        var pos = h.absolutePos(new BlockPos(2,2,2));
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(pos.east(), Block.byItem(Workstations.item("royal_smithing_table", 1).getItem()).defaultBlockState());
        var provider = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        var logic = (PackagedPatternProviderLogic) provider.getLogic();
        logic.getPatternInv().setItemDirect(0, PatternDetailsHelper.encodeProcessingPattern(borrow.inputs(), borrow.outputs()));
        h.runAfterDelay(50, () -> {
            logic.updatePatterns();
            var make = PatternDetailsHelper.decodePattern(logic.getPatternInv().getStackInSlot(0), level);
            h.assertTrue(logic.pushPattern(make, counters(borrow)), "empty provider can forge its first core");
            h.succeed();
        });
    }

    @GameTest(template = "anvilcraft_test")
    public static void nativeHammerTimeWarp(GameTestHelper h) {
        var level = h.getLevel();
        var pot = h.absolutePos(new BlockPos(2, 2, 2));
        var beacon = Block.byItem(Workstations.item("corrupted_beacon", 1).getItem()).defaultBlockState();
        level.setBlockAndUpdate(pot, Blocks.CAULDRON.defaultBlockState());
        level.setBlockAndUpdate(pot.below(), beacon.setValue(CorruptedBeaconBlock.LIT, true));
        var center = pot.getCenter();
        for (var stack : List.of(PPItems.BASIC_PACKAGED_CORE.toStack(), Workstations.item("transcendence_anvil_hammer", 1))) {
            level.addFreshEntity(new ItemEntity(level, center.x, center.y, center.z, stack, 0, 0, 0));
        }
        var player = h.makeMockPlayer(GameType.SURVIVAL);
        player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, Workstations.item("anvil_hammer", 1));
        h.assertTrue(AnvilHammerItem.dropAnvil(player, level, pot), "native hammer strike");
        var drops = level.getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(pot).inflate(1)).stream()
                .map(ItemEntity::getItem).filter(stack -> !stack.isEmpty()).toList();
        h.assertTrue(drops.size() == 1 && ItemStack.matches(drops.getFirst(), PPItems.ANVILCRAFT_HAMMER.toStack()),
                "only the warped core should remain: " + drops);
        h.succeed();
    }

    @GameTest(template = "anvilcraft_test", timeoutTicks = 180)
    public static void hammerTimeWarp(GameTestHelper h) {
        var level = h.getLevel();
        var pos = h.absolutePos(new BlockPos(2,2,2));
        var pot = pos.east();
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(pot, Blocks.CAULDRON.defaultBlockState());
        var beacon = Block.byItem(Workstations.item("corrupted_beacon", 1).getItem()).defaultBlockState();
        var basic = item("ae2ltpp:basic_packaged_core", 1);
        var hammer = item("anvilcraft:transcendence_anvil_hammer", 1);
        var core = item("ae2ltpp:anvilcraft_hammer_packaged_core", 1);
        var warp = order(core, basic, hammer);
        var provider = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        var logic = (PackagedPatternProviderLogic) provider.getLogic();
        logic.getPatternInv().setItemDirect(0, PatternDetailsHelper.encodeProcessingPattern(warp.inputs(), warp.outputs()));
        h.runAfterDelay(50, () -> {
            level.setBlockAndUpdate(pot.below(), beacon.setValue(CorruptedBeaconBlock.LIT, false));
            var source = IActionSource.empty();
            h.assertTrue(Hammer.match(level, pot, "minecraft:cauldron", warp, source) == null, "inactive beacon");
            level.setBlockAndUpdate(pot.below(), beacon.setValue(CorruptedBeaconBlock.LIT, true));
            h.assertTrue(Hammer.match(level, pot, "minecraft:cauldron", order(core, basic), source) == null, "hammer required");
            h.assertTrue(Hammer.match(level, pot, "minecraft:cauldron", order(core, hammer), source) == null, "basic core required");
            var result = Hammer.match(level, pot, "minecraft:cauldron", warp, source);
            h.assertTrue(result != null && result.outputs().equals(List.of(core)), "one core without hammer refund");
            logic.updatePatterns();
            var make = PatternDetailsHelper.decodePattern(logic.getPatternInv().getStackInSlot(0), level);
            h.assertTrue(logic.pushPattern(make, counters(warp)), "empty provider can time-warp its first core");
            h.succeed();
        });
    }

    @GameTest(template = "anvilcraft_test")
    public static void giantAndBootstrap(GameTestHelper h) {
        var level = h.getLevel();
        var giant = order(item("ae2ltpp:anvilcraft_giant_packaged_core", 1), item("ae2ltpp:giant_core_blank", 1),
                item("anvilcraft:giant_anvil", 1), item("anvilcraft:acceleration_ring", 1));
        var pattern = PatternDetailsHelper.decodePattern(PatternDetailsHelper.encodeProcessingPattern(
                giant.inputs(), giant.outputs()), level);
        h.assertTrue(PackagedCoreBootstrap.allows(pattern, AdapterIds.ANVILCRAFT_GIANT), "first core bootstrap");
        h.assertTrue(Structures.match(level, "spacetime_supercomputer", giant) != null, "all three real stages");
        h.assertTrue(Structures.match(level, "space_overcompressor", giant) == null, "wrong machine");
        h.assertTrue(Structures.match(level, "spacetime_supercomputer", new Order(giant.inputs().subList(0,2),
                giant.outputs())) == null, "ring required");
        var diamond = order(item("minecraft:diamond_block", 1), item("minecraft:coal_block", 27));
        h.assertTrue(Structures.match(level, "space_overcompressor", diamond) != null, "coal compression");
        h.assertTrue(Structures.match(level, "minecraft:crafting_table", diamond) == null, "no ordinary table");
        var cube = order(item("anvilcraft:hypercube", 1), item("anvilcraft:tempering_glass", 81));
        h.assertTrue(Structures.match(level, "spacetime_supercomputer", cube) != null, "81 glass");
        h.succeed();
    }

    @GameTest(template = "anvilcraft_test")
    public static void workstations(GameTestHelper h) {
        var level = h.getLevel();
        var source = IActionSource.empty();
        var sword = new ItemStack(Items.IRON_SWORD);
        var renamed = sword.copy();
        renamed.set(DataComponents.CUSTOM_NAME, Component.literal("Forge"));
        renamed.set(DataComponents.REPAIR_COST, 0);
        var rename = order(Order.item(renamed), Order.item(sword));
        h.assertTrue(Workstations.match(level, "frost_anvil", rename, source) != null, "free rename");
        h.assertTrue(Workstations.match(level, "royal_anvil", rename, source) == null, "no XP");
        var gold = sword.copy();
        gold.set(DataComponents.REPAIR_COST, 9);
        var clean = sword.copy();
        clean.set(DataComponents.REPAIR_COST, 0);
        var polish = new Order(List.of(Order.item(gold), item("minecraft:gold_block", 1)),
                List.of(Order.item(clean), item("anvilcraft:cursed_gold_block", 1)));
        h.assertTrue(Workstations.match(level, "royal_grindstone", polish, source) != null, "gold receipt");
        h.assertTrue(Workstations.match(level, "frost_grindstone", polish, source) == null, "wrong tier");
        h.succeed();
    }

    @GameTest(template = "anvilcraft_test")
    public static void crushing(GameTestHelper h) {
        var level = h.getLevel();
        var pos = h.absolutePos(new BlockPos(1,1,1));
        level.setBlockAndUpdate(pos, Block.byItem(Workstations.item("crushing_table", 1).getItem()).defaultBlockState());
        var wheat = order(item("anvilcraft:flour", 1), item("minecraft:wheat", 1));
        var pattern = PatternDetailsHelper.decodePattern(PatternDetailsHelper.encodeProcessingPattern(
                wheat.inputs(), wheat.outputs()), level);
        var adapter = AnvilCraftAdapter.HAMMER;
        var binding = adapter.bind(level, pos, pattern);
        h.assertTrue(binding != null, "wheat guaranteed flour");
        var counters = new KeyCounter();
        counters.add(wheat.inputs().getFirst().what(), 1);
        int sum = 0;
        for (int i = 0; i < 128; i++) {
            var result = adapter.planVirtualWithBinding(level, pos, pattern, new KeyCounter[]{counters},
                    binding.handle(), IActionSource.empty());
            sum += result.outputs().stream().mapToInt(s -> (int) s.amount()).sum();
        }
        h.assertTrue(sum > 128 && sum < 256, "roll per craft");
        h.succeed();
    }

    private static GenericStack fluid(String id, int amount) {
        var fluid = BuiltInRegistries.FLUID.get(ResourceLocation.parse(id));
        return new GenericStack(AEFluidKey.of(fluid), amount);
    }

    @GameTest(template = "anvilcraft_test")
    public static void cauldron(GameTestHelper h) {
        var level = h.getLevel();
        var center = h.absolutePos(new BlockPos(2, 2, 2));
        var block = (LargeCauldronBlock) Block.byItem(Workstations.item("large_cauldron", 1).getItem());
        for (var part : block.getParts()) {
            var state = block.defaultBlockState().setValue(LargeCauldronBlock.HALF, part);
            level.setBlock(center.offset(block.getOffset(state)).subtract(block.getMainPartOffset()), state, 18);
        }
        var edge = center.offset(1, 1, 1);
        var mixing = order(item("minecraft:obsidian", 1), fluid("minecraft:water", 1000), fluid("minecraft:lava", 1000));
        h.assertTrue(Cauldrons.match(level, edge, "large_cauldron", mixing, List.of(), IActionSource.empty()) != null,
                "multi-tank order via outer part");
        var blank = order(fluid("anvilcraft:liquid_enchantment", 1), item("minecraft:lapis_lazuli", 3),
                fluid("anvilcraft:exp_fluid", 2000));
        h.assertTrue(Cauldrons.match(level, center, "large_cauldron", blank, Order.items(blank.inputs()),
                IActionSource.empty()) != null, "exact native 2000 mB");
        var liquid = ((AEFluidKey) blank.outputs().getFirst().what()).toStack(64);
        liquid.set(ModComponents.LIQUID_ENCHANTMENT, Enchantments.FORTUNE);
        var fortune = Order.fluid(liquid);
        liquid.set(ModComponents.LIQUID_ENCHANTMENT, Enchantments.LOOTING);
        var looting = Order.fluid(liquid);
        var split = new Order(List.of(item("anvilcraft:transcendium_ingot", 1), fluid("anvilcraft:liquid_enchantment", 128)),
                List.of(fortune, looting));
        h.assertTrue(Cauldrons.match(level, center, "large_cauldron", split, Order.items(split.inputs()),
                IActionSource.empty()) != null, "separate fluid components");
        var wrong = new Order(split.inputs(), List.of(fortune, fortune));
        h.assertTrue(Cauldrons.match(level, center, "large_cauldron", wrong, Order.items(split.inputs()),
                IActionSource.empty()) == null, "cannot duplicate fortune");
        var small = center.east(2);
        level.setBlockAndUpdate(small, Blocks.CAULDRON.defaultBlockState());
        h.assertTrue(AnvilCraftAdapter.HAMMER.recognizesMain(level, small, null), "ordinary cauldron");
        h.assertTrue(Cauldrons.match(level, small, "minecraft:cauldron", blank, Order.items(blank.inputs()),
                IActionSource.empty()) == null, "single tank capacity");
        var bamboo = order(item("minecraft:bamboo_block", 1), item("minecraft:bamboo", 9));
        h.assertTrue(Cauldrons.match(level, small, "minecraft:cauldron", bamboo, Order.items(bamboo.inputs()),
                IActionSource.empty()) != null, "item compression");
        level.setBlock(center.offset(-1, -1, 0), Blocks.AIR.defaultBlockState(), 18);
        h.assertTrue(Cauldrons.resolve(level, edge, "large_cauldron") == null, "broken pot");
        h.succeed();
    }

    @GameTest(template = "anvilcraft_test")
    public static void reusable(GameTestHelper h) {
        var level = h.getLevel();
        var source = IActionSource.empty();
        var key = item("minecraft:trial_key", 1);
        var copper = item("minecraft:copper_ingot", 1);
        var tuff = item("minecraft:polished_tuff", 1);
        var borrow = order(item("minecraft:trial_key", 2), key, copper, tuff);
        h.assertTrue(Workstations.match(level, "jewelcrafting_table", borrow, source) != null, "return and net product");
        h.assertTrue(Workstations.match(level, "jewelcrafting_table", order(key, copper, tuff), source) == null, "no stock");
        h.assertTrue(Workstations.match(level, "jewelcrafting_table", order(key, key, copper, tuff), source) == null, "missing return");
        var template = item("minecraft:netherite_upgrade_smithing_template", 1);
        var diamond = item("minecraft:diamond_sword", 1);
        var netherite = item("minecraft:netherite_ingot", 1);
        var sword = item("minecraft:netherite_sword", 1);
        var upgrade = new Order(List.of(template, diamond, netherite), List.of(sword, template));
        h.assertTrue(Workstations.match(level, "royal_smithing_table", upgrade, source) != null, "borrow template");
        var builtIn = order(sword, diamond, netherite);
        h.assertTrue(Workstations.match(level, "transcendence_smithing_table", builtIn, source) != null, "built-in");
        h.assertTrue(Workstations.match(level, "royal_smithing_table", builtIn, source) == null, "template needed");
        h.succeed();
    }

    private static KeyCounter[] counters(Order order) {
        var counter = new KeyCounter();
        order.inputs().forEach(s -> counter.add(s.what(), s.amount()));
        return new KeyCounter[]{counter};
    }

    @GameTest(template = "anvilcraft_test", timeoutTicks = 160)
    public static void wirelessFirstCore(GameTestHelper h) {
        var level = h.getLevel();
        var pos = h.absolutePos(new BlockPos(2,2,2));
        var target = pos.east(3);
        level.setBlockAndUpdate(pos, PPBlocks.WIRELESS_PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(target, Block.byItem(Workstations.item("spacetime_supercomputer", 1).getItem()).defaultBlockState());
        var provider = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        var logic = (PackagedPatternProviderLogic) provider.getLogic();
        var giant = order(item("ae2ltpp:anvilcraft_giant_packaged_core", 1), item("ae2ltpp:giant_core_blank", 1),
                item("anvilcraft:giant_anvil", 1), item("anvilcraft:acceleration_ring", 1));
        var cube = order(item("anvilcraft:hypercube", 1), item("anvilcraft:tempering_glass", 81));
        logic.getPatternInv().setItemDirect(0, PatternDetailsHelper.encodeProcessingPattern(giant.inputs(), giant.outputs()));
        logic.getPatternInv().setItemDirect(1, PatternDetailsHelper.encodeProcessingPattern(cube.inputs(), cube.outputs()));
        h.runAfterDelay(50, () -> {
            logic.updatePatterns();
            h.assertTrue(provider.addOrUpdateConnection(level.dimension(), target, Direction.WEST), "empty-slot wireless");
            var make = PatternDetailsHelper.decodePattern(logic.getPatternInv().getStackInSlot(0), level);
            var other = PatternDetailsHelper.decodePattern(logic.getPatternInv().getStackInSlot(1), level);
            h.assertTrue(!logic.pushPattern(other, counters(cube)), "no other products before installation");
            h.assertTrue(logic.pushPattern(make, counters(giant)), "first core dispatch without installed core");
            h.succeed();
        });
    }

    @GameTest(template = "anvilcraft_test")
    public static void mass(GameTestHelper h) {
        var level = h.getLevel();
        var pos = h.absolutePos(new BlockPos(2,2,2));
        level.setBlockAndUpdate(pos, Block.byItem(Workstations.item("space_overcompressor", 1).getItem()).defaultBlockState());
        var machine = (SpaceOvercompressorBlockEntity) level.getBlockEntity(pos);
        var mass = order(item("anvilcraft:neutronium_ingot", 1), item("anvilcraft:ember_metal_block", 501));
        var adapter = AnvilCraftAdapter.HAMMER;
        var result = adapter.planVirtualWithBinding(level, pos, null, counters(mass), mass, IActionSource.empty());
        h.assertTrue(result != null && machine.getStoredMass() == 0, "planning never charges mass");
        h.assertTrue(result.commit().apply(s -> {}), "commit mass");
        h.assertTrue(machine.getStoredMass() == 20000, "mass remainder");
        h.assertTrue(adapter.forCore(level, pos, PPItems.ANVILCRAFT_GIANT.toStack()) == AnvilCraftAdapter.GIANT,
                "shared compressor switches core");
        h.succeed();
    }


    @GameTest(template = "anvilcraft_test", timeoutTicks = 180)
    public static void combinedProvider(GameTestHelper h) {
        var level = h.getLevel();
        var pos = h.absolutePos(new BlockPos(2,2,2));
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(pos.east().below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(pos.east(), Block.byItem(Workstations.item("royal_anvil", 1).getItem()).defaultBlockState());
        level.setBlockAndUpdate(pos.north(), Block.byItem(Workstations.item("jewelcrafting_table", 1).getItem()).defaultBlockState());
        var provider = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        provider.getAdapterInv().setItemDirect(0, PPItems.ANVILCRAFT_WORKSTATION.toStack());
        var logic = (PackagedPatternProviderLogic) provider.getLogic();
        var sword = new ItemStack(Items.IRON_SWORD);
        var name = sword.copy();
        name.set(DataComponents.CUSTOM_NAME, Component.literal("Example"));
        name.set(DataComponents.REPAIR_COST, 0);
        var exp = fluid("anvilcraft:exp_fluid", 40);
        var rename = order(Order.item(name), Order.item(sword), exp);
        var sample = item("minecraft:trial_key", 1);
        var copy = order(sample, item("minecraft:copper_ingot", 1), item("minecraft:polished_tuff", 1));
        logic.getPatternInv().setItemDirect(0, PatternDetailsHelper.encodeProcessingPattern(rename.inputs(), rename.outputs()));
        logic.getPatternInv().setItemDirect(1, PatternDetailsHelper.encodeProcessingPattern(copy.inputs(), copy.outputs()));
        var stock = new KeyCounter();
        var store = new MEStorage() {
            @Override public long insert(AEKey key, long amount, Actionable mode, IActionSource source) {
                if (mode == Actionable.MODULATE) stock.add(key, amount);
                return amount;
            }
            @Override public long extract(AEKey key, long amount, Actionable mode, IActionSource source) {
                long accepted = Math.min(amount, stock.get(key));
                if (mode == Actionable.MODULATE) stock.add(key, -accepted);
                return accepted;
            }
            @Override public void getAvailableStacks(KeyCounter target) { target.addAll(stock); }
            @Override public Component getDescription() { return Component.literal("AnvilCraft test"); }
        };
        h.runAfterDelay(50, () -> {
            provider.getMainNode().getGrid().getStorageService().addGlobalStorageProvider(m -> m.mount(store, 0));
            logic.updatePatterns();
            var jewel = PatternDetailsHelper.decodePattern(logic.getPatternInv().getStackInSlot(1), level);
            var anvil = PatternDetailsHelper.decodePattern(logic.getPatternInv().getStackInSlot(0), level);
            h.assertTrue(!logic.pushPattern(jewel, counters(copy)), "reject craftable-only key");
            stock.add(sample.what(), 1);
            h.assertTrue(logic.pushPattern(jewel, counters(copy)), "live sample check");
            h.assertTrue(stock.get(sample.what()) == 1, "preserve last sample");
            stock.add(sample.what(), -1);
            h.assertTrue(!logic.pushPattern(jewel, counters(copy)), "recheck after downstream extraction");
            stock.add(exp.what(), 99);
            h.assertTrue(!logic.pushPattern(anvil, counters(rename)), "one mB short");
            h.assertTrue(stock.get(exp.what()) == 99, "no partial charge");
            stock.add(exp.what(), 2);
            h.assertTrue(logic.pushPattern(anvil, counters(rename)), "split fee");
            h.assertTrue(stock.get(exp.what()) == 1, "one level costs 140 mB including pattern 40 mB");
            h.succeed();
        });
    }

    @GameTest(template = "anvilcraft_test")
    public static void manualStages(GameTestHelper h) { manual(h, false); }

    @GameTest(template = "anvilcraft_test")
    public static void manualCancellation(GameTestHelper h) { manual(h, true); }

    private static void manual(GameTestHelper h, boolean cancel) {
        var level = h.getLevel();
        var center = h.absolutePos(new BlockPos(2,4,2));
        var corner = center.offset(-1,-3,-1);
        var middle = center.below(2);
        level.setBlockAndUpdate(center, Block.byItem(Workstations.item("spacetime_supercomputer", 1).getItem()).defaultBlockState());
        var computer = (SpacetimeSupercomputerBlockEntity) level.getBlockEntity(center);
        var recipe = (Multiblock4DRecipe) level.getRecipeManager().byKey(
                ResourceLocation.parse("ae2ltpp:packaged_core/anvilcraft_giant_packaged_core")).orElseThrow().value();
        level.setBlockAndUpdate(middle, PPBlocks.GIANT_CORE_BLANK.get().defaultBlockState());
        step(h, recipe, center, corner);
        h.assertTrue(computer.getProcessingStep() == 1 && level.getBlockState(middle).isAir(), "consume blank");
        var anvil = (GiantAnvilBlock) Block.byItem(Workstations.item("giant_anvil", 1).getItem());
        for (var part : anvil.getParts()) {
            var state = anvil.placedState(part, anvil.defaultBlockState());
            level.setBlock(middle.offset(anvil.getOffset(state)).subtract(anvil.getMainPartOffset()), state, 18);
        }
        step(h, recipe, center, corner);
        h.assertTrue(computer.getProcessingStep() == 2, "consume anvil");
        var tag = computer.saveWithoutMetadata(level.registryAccess());
        h.assertTrue(tag.getList("pendingDrops", 10).size() == 2, "refund exactly one anvil and one blank");
        if (cancel) {
            computer.dropProcessingInputs();
            computer.dropProcessingInputs();
            var refunds = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                    new net.minecraft.world.phys.AABB(middle).inflate(2)).stream().map(e -> e.getItem()).toList();
            h.assertTrue(refunds.size() == 2 && refunds.stream().anyMatch(s -> s.is(anvil.asItem()) && s.getCount() == 1)
                    && refunds.stream().anyMatch(s -> s.is(PPBlocks.GIANT_CORE_BLANK.asItem()) && s.getCount() == 1),
                    "return both materials once");
            h.succeed();
            return;
        }
        var ring = (AccelerationRingBlock) Block.byItem(Workstations.item("acceleration_ring", 1).getItem());
        for (var part : ring.getParts()) {
            var state = ring.placedState(part, ring.defaultBlockState());
            level.setBlock(middle.subtract(ring.getMainPartPos(BlockPos.ZERO, state)), state, 18);
        }
        step(h, recipe, center, corner);
        h.assertTrue(computer.getProcessingRecipe() == null, "final stage complete");
        var drops = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                new net.minecraft.world.phys.AABB(middle).inflate(2));
        h.assertTrue(drops.size() == 1 && drops.getFirst().getItem().is(PPItems.ANVILCRAFT_GIANT.get()), "one core drop " + drops.stream().map(e -> e.getItem()).toList());
        h.succeed();
    }

    private static void step(GameTestHelper h, Multiblock4DRecipe recipe, BlockPos center, BlockPos corner) {
        var level = h.getLevel();
        var layers = new ArrayList<List<List<net.minecraft.world.level.block.state.BlockState>>>();
        for (int y = 0; y < 3; y++) {
            var layer = new ArrayList<List<net.minecraft.world.level.block.state.BlockState>>();
            for (int z = 0; z < 3; z++) {
                var row = new ArrayList<net.minecraft.world.level.block.state.BlockState>();
                for (int x = 0; x < 3; x++) row.add(level.getBlockState(corner.offset(x,y,z)));
                layer.add(row);
            }
            layers.add(layer);
        }
        var input = new MultiblockInput(layers, 3, center);
        var current = ((SpacetimeSupercomputerBlockEntity) level.getBlockEntity(center)).getProcessingStep();
        h.assertTrue(recipe.matches(input, level), "physical recipe at step " + current);
        recipe.assemble(level, center, corner, input);
    }


    @GameTest(template = "anvilcraft_test")
    public static void smithingTiers(GameTestHelper h) {
        var level = h.getLevel();
        var source = IActionSource.empty();
        var ember = item("anvilcraft:ember_anvil", 1);
        var frost = item("anvilcraft:frost_anvil", 1);
        var mold = item("anvilcraft:two_to_one_smithing_template", 1);
        var combined = new Order(List.of(mold, item("anvilcraft:multiphase_transcendium", 1), ember, frost),
                List.of(item("anvilcraft:transcendence_anvil", 1), mold));
        h.assertTrue(Workstations.match(level, "ember_smithing_table", combined, source) != null, "two into one");
        h.assertTrue(Workstations.match(level, "royal_smithing_table", combined, source) == null, "tier gate");
        var permutation = item("anvilcraft:permutation_smithing_template", 1);
        var transform = new Order(List.of(permutation, ember, item("anvilcraft:frost_metal_ingot", 3)),
                List.of(frost, permutation));
        h.assertTrue(Workstations.match(level, "frost_smithing_table", transform, source) != null, "frost permutation");
        var insufficient = new Order(List.of(permutation, ember, item("anvilcraft:frost_metal_ingot", 2)), transform.outputs());
        h.assertTrue(Workstations.match(level, "frost_smithing_table", insufficient, source) == null, "option cost");
        h.succeed();
    }

    @GameTest(template = "anvilcraft_test")
    public static void enchantments(GameTestHelper h) {
        var level = h.getLevel();
        var sharpness = level.registryAccess().holderOrThrow(Enchantments.SHARPNESS);
        var unbreaking = level.registryAccess().holderOrThrow(Enchantments.UNBREAKING);
        var sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.enchant(sharpness, 5);
        sword.enchant(unbreaking, 3);
        var kept = new ItemStack(Items.DIAMOND_SWORD);
        kept.enchant(unbreaking, 3);
        var stripped = order(Order.item(kept), Order.item(sword));
        var result = Workstations.match(level, "frost_grindstone", stripped, IActionSource.empty());
        h.assertTrue(result != null && result.outputs().size() == 2 && result.outputs().getLast().amount() % 20 == 0, "XP roll");
        kept.set(DataComponents.REPAIR_COST, 1);
        var book = EnchantedBookItem.createForEnchantment(new EnchantmentInstance(sharpness, 5));
        var transfer = new Order(List.of(Order.item(sword), item("minecraft:book", 1), fluid("anvilcraft:exp_fluid", 1100)),
                List.of(Order.item(book), Order.item(kept)));
        h.assertTrue(Workstations.match(level, "ember_grindstone", transfer, IActionSource.empty()) != null, "1100 mB and sword");
        h.assertTrue(Workstations.match(level, "transcendence_grindstone", transfer, IActionSource.empty()) != null, "transfer");
        var excess = new Order(List.of(Order.item(sword), item("minecraft:book", 1), fluid("anvilcraft:exp_fluid", 1200)),
                transfer.outputs());
        var paid = Workstations.match(level, "ember_grindstone", excess, IActionSource.empty());
        h.assertTrue(paid != null && paid.outputs().getLast().equals(fluid("anvilcraft:exp_fluid", 100)), "refund excess");
        var lost = new Order(transfer.inputs(), List.of(Order.item(book)));
        h.assertTrue(Workstations.match(level, "ember_grindstone", lost, IActionSource.empty()) == null, "no loss of source");
        h.succeed();
    }


    @GameTest(template = "anvilcraft_test")
    public static void fixedTools(GameTestHelper h) {
        var level = h.getLevel();
        var pos = h.absolutePos(new BlockPos(2,2,2));
        var source = IActionSource.empty();
        var polish = order(item("minecraft:copper_block", 1), item("minecraft:waxed_copper_block", 1));
        var stone = Blocks.GRINDSTONE.defaultBlockState();
        level.setBlockAndUpdate(pos, stone);
        h.assertTrue(Hammer.match(level, pos, "minecraft:grindstone", polish, source) == null, "floor grindstone");
        level.setBlockAndUpdate(pos.above(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(pos, stone.setValue(net.minecraft.world.level.block.GrindstoneBlock.FACE,
                net.minecraft.world.level.block.state.properties.AttachFace.CEILING));
        h.assertTrue(Hammer.match(level, pos, "minecraft:grindstone", polish, source) != null, "ceiling grindstone");
        level.setBlockAndUpdate(pos, Blocks.IRON_TRAPDOOR.defaultBlockState()
                .setValue(net.minecraft.world.level.block.TrapDoorBlock.HALF, net.minecraft.world.level.block.state.properties.Half.TOP));
        var clay = order(item("minecraft:clay_ball", 4), item("minecraft:clay", 1));
        h.assertTrue(Hammer.match(level, pos, "minecraft:iron_trapdoor", clay, source) != null, "unpack clay");
        level.setBlockAndUpdate(pos, Blocks.CAULDRON.defaultBlockState());
        var squeeze = new Order(List.of(item("minecraft:magma_block", 1)),
                List.of(item("minecraft:netherrack", 1), fluid("minecraft:lava", 250)));
        h.assertTrue(Hammer.match(level, pos, "minecraft:cauldron", squeeze, source) != null, "squeeze magma");
        var cook = order(item("minecraft:cooked_beef", 1), item("minecraft:beef", 1));
        level.setBlockAndUpdate(pos.below(), Blocks.CAMPFIRE.defaultBlockState());
        h.assertTrue(Hammer.match(level, pos, "minecraft:cauldron", cook, source) != null, "campfire cooking");
        level.setBlockAndUpdate(pos.below(), Blocks.CAMPFIRE.defaultBlockState()
                .setValue(net.minecraft.world.level.block.CampfireBlock.LIT, false));
        h.assertTrue(Hammer.match(level, pos, "minecraft:cauldron", cook, source) == null, "extinguished");
        h.succeed();
    }

    @GameTest(template = "anvilcraft_test")
    public static void uniqueStamp(GameTestHelper h) {
        var level = h.getLevel();
        var pos = h.absolutePos(new BlockPos(1,1,1));
        level.setBlockAndUpdate(pos, Block.byItem(Workstations.item("stamping_platform", 1).getItem()).defaultBlockState());
        var one = item("anvilcraft:permutation_smithing_template", 1);
        var two = item("anvilcraft:deformation_smithing_template", 1);
        var result = item("anvilcraft:two_to_one_smithing_template", 1);
        h.assertTrue(Hammer.match(level, pos, "stamping_platform", order(result, one, two), IActionSource.empty()) != null, "unique");
        h.assertTrue(Hammer.match(level, pos, "stamping_platform", order(result, one, one), IActionSource.empty()) == null, "duplicates");
        h.succeed();
    }

}
