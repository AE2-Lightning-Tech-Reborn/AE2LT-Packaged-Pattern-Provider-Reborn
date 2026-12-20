package com.moakiee.ae2ltppbatchtest;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

import appeng.api.config.Actionable;
import appeng.api.config.LockCraftingMode;
import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.networking.crafting.CalculationStrategy;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.blockentity.storage.DriveBlockEntity;
import appeng.core.definitions.AEBlocks;
import appeng.core.definitions.AEItems;
import appeng.menu.SlotSemantics;
import appeng.menu.me.crafting.CraftConfirmMenu;

import com.moakiee.ae2lt.api.compat.ValueIO;
import com.moakiee.ae2lt.packaged.blockentity.ExtendedPackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.PackagedPatternProviderLogic;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchExecutor;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapterRegistry;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BatchCopies;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs;
import com.moakiee.ae2lt.packaged.logic.multiblock.shared.CucumberInventoryAccess;
import com.moakiee.ae2lt.packaged.logic.resonant.ResonantLayout;
import com.moakiee.ae2lt.packaged.menu.CoreOrderConfirmation;
import com.moakiee.ae2lt.packaged.menu.PackagedPatternProviderMenu;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ProviderMode;
import com.moakiee.ae2lt.packaged.recipe.CoreUpgradeRecipes;
import com.moakiee.ae2lt.packaged.registry.PPBlocks;
import com.moakiee.ae2lt.packaged.registry.PPDataComponents;
import com.moakiee.ae2lt.packaged.registry.PPItems;

import io.github.lounode.ae2cs.common.init.AECSDataComponents;
import io.github.lounode.ae2cs.common.me.crafting.EncodedResonatingPattern;
import io.github.lounode.ae2cs.common.me.crafting.ResonatingPatternDetails;

public final class BatchProviderGameTests {
    public static void ecBatchPreservesRemaindersAndSurvivesReload(GameTestHelper helper) {
        var pos = helper.absolutePos(new BlockPos(2,2,2));
        var level = helper.getLevel();
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(pos.east(), BuiltInRegistries.BLOCK.get(id("extendedcrafting:basic_table")).orElseThrow().value().defaultBlockState());
        var be = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        be.getAdapterInv().setItemDirect(0, PPItems.EC_BASIC_ADAPTER.toStack());
        var logic = (PackagedPatternProviderLogic) be.getLogic();
        var input = List.of(stack(Items.MILK_BUCKET,1), stack(Items.IRON_INGOT,1));
        logic.getPatternInv().setItemDirect(0, PatternDetailsHelper.encodeProcessingPattern(input, List.of(stack(Items.DIAMOND,1))));
        helper.runAfterDelay(50, () -> {
            logic.updatePatterns();
            IPatternDetails pattern = logic.getAvailablePatterns().getFirst();
            var template = counters(input);
            helper.assertTrue(logic.getBatchCapacity(pattern) == Long.MAX_VALUE, "EC workbench has no provider copy cap");
            helper.assertTrue(logic.pushBatch(pattern, template, 70) == 0, "one dispatch accepts all 70 copies");
            helper.assertTrue(template[0].get(AEItemKey.of(Items.MILK_BUCKET)) == 1
                    && template[1].get(AEItemKey.of(Items.IRON_INGOT)) == 1, "borrowed input template stays unchanged");
            helper.assertTrue(logic.getBatchCapacity(pattern) == Long.MAX_VALUE && logic.pushPattern(pattern, BatchCopies.copy(template)),
                    "another ordinary push is allowed in the same tick");
            var saved = new CompoundTag();
            logic.writeToNBT(com.moakiee.ae2lt.api.compat.ValueIO.output(saved, level.registryAccess()));
            var before = new ArrayList<ItemStack>(); logic.addDrops(before);
            helper.assertTrue(count(before, Items.DIAMOND) == 71 && count(before, Items.BUCKET) == 71,
                    "all batch products and per-copy bucket remainders are owned before flush");
            logic.clearContent();
            logic.readFromNBT(com.moakiee.ae2lt.api.compat.ValueIO.input(saved, level.registryAccess()));
            var after = new ArrayList<ItemStack>(); logic.addDrops(after);
            helper.assertTrue(count(after, Items.DIAMOND) == 71 && count(after, Items.BUCKET) == 71, "reload preserves exact products and remainders");
            logic.getConfigManager().putSetting(Settings.LOCK_CRAFTING_MODE, LockCraftingMode.LOCK_UNTIL_RESULT);
            helper.assertTrue(logic.getBatchCapacity(pattern) <= 1 && logic.pushBatch(pattern, template, 8) == 8, "lock-until-result keeps single-copy dispatch");
            logic.getConfigManager().putSetting(Settings.LOCK_CRAFTING_MODE, LockCraftingMode.NONE);
            logic.getConfigManager().putSetting(Settings.BLOCKING_MODE, YesNo.YES);
            helper.assertTrue(logic.pushBatch(pattern, template, 8) == 8, "blocking keeps single-copy dispatch");
            logic.getConfigManager().putSetting(Settings.BLOCKING_MODE, YesNo.NO);
            logic.clearContent();
            var empty = new ArrayList<ItemStack>(); logic.addDrops(empty);
            helper.assertTrue(count(empty, Items.DIAMOND) == 0 && count(empty, Items.BUCKET) == 0, "clear does not duplicate pending drops");
            System.out.println("PP_BATCH_EC_PASS copies=70+1 leftover=0 buckets=71 template=unchanged reload=exact controls=single");
            helper.succeed();
        });
    }

    public static void terminalUpgrade(GameTestHelper helper) {
        var recipes = helper.getLevel().recipeAccess().recipeMap().byType(CoreUpgradeRecipes.TYPE.get());
        helper.assertTrue(recipes.size() == 6, "six table upgrades must decode");
        runTerminalOrder(helper, true);
    }

    public static void terminalInstall(GameTestHelper helper) {
        runTerminalOrder(helper, false);
    }

    private static void runTerminalOrder(GameTestHelper helper, boolean upgrade) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(pos.north(), AEBlocks.DRIVE.block().defaultBlockState());
        level.setBlockAndUpdate(pos.south(), AEBlocks.CRAFTING_STORAGE_64K.block().defaultBlockState());
        var drive = (DriveBlockEntity) level.getBlockEntity(pos.north());
        drive.getInternalInventory().insertItem(0, AEItems.ITEM_CELL_1K.stack(), false);
        var host = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        var logic = (PackagedPatternProviderLogic) host.getLogic();
        var inputs = new ArrayList<GenericStack>();
        inputs.add(stack(BuiltInRegistries.ITEM.getValue(id("extendedcrafting:luminessence")), 4));
        inputs.add(stack(BuiltInRegistries.ITEM.getValue(id("extendedcrafting:black_iron_ingot")), 2));
        if (upgrade) {
            host.getAdapterInv().setItemDirect(0, PPItems.EC_BASIC_ADAPTER.toStack());
            inputs.add(stack(BuiltInRegistries.ITEM.getValue(id("extendedcrafting:advanced_component")), 2));
        } else {
            var table = BuiltInRegistries.BLOCK.getValue(id("extendedcrafting:basic_table"));
            level.setBlockAndUpdate(pos.east(), table.defaultBlockState());
            inputs.add(stack(BuiltInRegistries.ITEM.getValue(id("extendedcrafting:basic_component")), 2));
            inputs.add(stack(PPItems.BASIC_PACKAGED_CORE.get(), 1));
        }
        int quantity = upgrade ? 1 : 3;
        var output = upgrade ? PPItems.EC_ADVANCED_ADAPTER.get() : PPItems.EC_BASIC_ADAPTER.get();
        var result = AEItemKey.of(output);
        var encoded = PatternDetailsHelper.encodeProcessingPattern(inputs, List.of(new GenericStack(result, 1)));
        logic.getPatternInv().setItemDirect(0, encoded);
        helper.runAfterDelay(50, () -> {
            var grid = host.getMainNode().getGrid();
            var storage = grid.getStorageService().getInventory();
            var source = IActionSource.ofMachine(host);
            for (var input : inputs) {
                long amount = input.amount() * quantity;
                long inserted = storage.insert(input.what(), amount, Actionable.MODULATE, source);
                helper.assertTrue(inserted == amount, "stock core materials");
            }
            helper.assertTrue(!grid.getCraftingService().getCpus().isEmpty(), "crafting CPU online");
            if (upgrade) {
                helper.assertTrue(!logic.pushPattern(logic.getAvailablePatterns().getFirst(), counters(inputs)),
                        "no upgrade without the local order");
            }
            var player = FakePlayerFactory.getMinecraft(level);
            var menu = new CraftConfirmMenu(42, player.getInventory(), host);
            menu.setLocator(appeng.menu.locator.MenuLocators.forBlockEntity(host));
            helper.assertTrue(menu.planJob(result, quantity, CalculationStrategy.REPORT_MISSING_ITEMS), "plan order");
            var submitted = new boolean[1];
            helper.succeedWhen(() -> {
                if (!submitted[0]) {
                    menu.broadcastChanges();
                    helper.assertTrue(menu.getPlan() != null, "waiting for terminal plan");
                    var state = (CoreOrderConfirmation) menu;
                    String mode = upgrade ? "upgrade" : "install";
                    helper.assertTrue(mode.equals(state.ae2ltpp$coreMode()),
                            "expected " + mode + ", got " + state.ae2ltpp$coreMode());
                    helper.assertTrue(upgrade == host.getInstalledAdapterStack().is(PPItems.EC_BASIC_ADAPTER.get()),
                            "planning must preserve the slot");
                    submitted[0] = true;
                    menu.startJob();
                }
                helper.assertTrue(host.getInstalledAdapterStack().is(output), "waiting for automatic installation");
                helper.assertTrue(host.getCoreOrder().canAcceptTerminalOrder(), "the crafting link must finish");
                for (var input : inputs) {
                    helper.assertTrue(storage.extract(input.what(), 1, Actionable.SIMULATE, source) == 0,
                            "core material was consumed");
                }
                helper.assertTrue(storage.extract(result, quantity, Actionable.SIMULATE, source) == quantity - 1,
                        "only the exact surplus should reach ME storage");
            });
        });
    }

    public static void resonantDelivery(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        var anchor = pos.east();
        var child = anchor.south();
        level.setBlockAndUpdate(pos, PPBlocks.WIRELESS_PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(anchor, Blocks.BARREL.defaultBlockState());
        level.setBlockAndUpdate(child, Blocks.BARREL.defaultBlockState());
        var host = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        var logic = (PackagedPatternProviderLogic) host.getLogic();
        var core = PPItems.RESONANT_ADAPTER.toStack();
        var source = GlobalPos.of(level.dimension(), anchor);
        var forward = ResonantLayout.forward(level.getBlockState(anchor), Direction.WEST);
        core.set(PPDataComponents.RESONANT_LAYOUT.get(), new ResonantLayout(
                source, id("minecraft:barrel"), forward, Direction.WEST, 0, List.of()
        ));
        host.getAdapterInv().setItemDirect(0, core);
        helper.assertTrue(host.addOrUpdateConnection(level.dimension(), anchor, Direction.WEST), "bind anchor");

        var inputs = List.of(stack(Items.IRON_INGOT, 3), stack(Items.GOLD_INGOT, 2));
        var encoded = PatternDetailsHelper.encodeProcessingPattern(inputs, List.of(stack(Items.DIAMOND, 1)));
        var first = (Container) level.getBlockEntity(anchor);
        var second = (Container) level.getBlockEntity(child);
        for (int i = 1; i < first.getContainerSize(); i++) {
            first.setItem(i, new ItemStack(Items.STONE, 64));
        }
        logic.getPatternInv().setItemDirect(0, encoded);
        helper.runAfterDelay(50, () -> {
            logic.updatePatterns();
            var pattern = logic.getAvailablePatterns().getFirst();
            helper.assertTrue(!logic.pushPattern(pattern, counters(inputs)), "two inputs cannot share one empty slot");
            helper.assertTrue(first.getItem(0).isEmpty(), "failed reservation rolled back");

            var crystal = ResonatingPatternDetails.encode(encoded);
            var component = AECSDataComponents.ENCODED_RESONATING_PATTERN.get();
            var mark = new EncodedResonatingPattern.Target(GlobalPos.of(level.dimension(), child), Direction.UP);
            crystal.set(component, crystal.get(component).withTarget(1, mark));
            logic.getPatternInv().setItemDirect(0, crystal);
            var saved = host.saveWithoutMetadata(level.registryAccess());
            host.loadTag(ValueIO.input(saved, level.registryAccess()));
            logic.updatePatterns();
            var routed = logic.getAvailablePatterns().getFirst();
            helper.assertTrue(logic.pushBatch(routed, counters(inputs), 4) == 3, "accept one resonant craft");
            helper.assertTrue(first.countItem(Items.IRON_INGOT) == 3 && first.countItem(Items.GOLD_INGOT) == 0,
                    "unmarked input goes to the main machine once");
            helper.assertTrue(second.countItem(Items.GOLD_INGOT) == 2, "marked input goes to the child once");
            helper.succeed();
        });
    }

    public static void extendedLastPage(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        var table = BuiltInRegistries.BLOCK.getValue(id("extendedcrafting:basic_table"));
        level.setBlockAndUpdate(pos, PPBlocks.EXTENDED_PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(pos.east(), table.defaultBlockState());
        var host = (ExtendedPackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        host.getAdapterInv().setItemDirect(0, PPItems.EC_BASIC_ADAPTER.toStack());
        var logic = (PackagedPatternProviderLogic) host.getLogic();
        var input = List.of(stack(Items.MILK_BUCKET, 1), stack(Items.IRON_INGOT, 1));
        var encoded = PatternDetailsHelper.encodeProcessingPattern(input, List.of(stack(Items.DIAMOND, 1)));
        logic.getPatternInv().setItemDirect(143, encoded);

        helper.runAfterDelay(50, () -> {
            var player = FakePlayerFactory.getMinecraft(level);
            var menu = new PackagedPatternProviderMenu(7, player.getInventory(), host);
            var slots = menu.getSlots(SlotSemantics.ENCODED_PATTERN);
            helper.assertTrue(menu.getTotalPages() == 4 && !slots.get(143).isActive(), "last page starts hidden");
            menu.showPage(3);
            helper.assertTrue(!slots.getFirst().isActive() && slots.get(143).isActive()
                    && slots.get(143).hasItem(), "fourth page exposes the last pattern");
            logic.updatePatterns();
            var pattern = logic.getAvailablePatterns().getFirst();
            helper.assertTrue(logic.getMachineRecognition().count() == 1, "recognizes adjacent table");
            helper.assertTrue(logic.pushBatch(pattern, counters(input), 3) == 0, "last page works in normal mode");

            host.setProviderMode(ProviderMode.WIRELESS);
            helper.assertTrue(logic.getMachineRecognition().count() == 0, "mode switch invalidates adjacent lanes");
            helper.assertTrue(host.addOrUpdateConnection(level.dimension(), pos.east(), Direction.WEST), "link table");
            var saved = host.saveWithoutMetadata(level.registryAccess());
            host.setProviderMode(ProviderMode.NORMAL);
            logic.getPatternInv().setItemDirect(143, ItemStack.EMPTY);
            host.loadTag(ValueIO.input(saved, level.registryAccess()));
            logic.updatePatterns();
            helper.assertTrue(host.isWirelessProvider() && logic.getMachineRecognition().count() == 1,
                    "wireless mode and connection survive reload");
            helper.assertTrue(!logic.getPatternInv().getStackInSlot(143).isEmpty(), "last pattern survived reload");
            var restored = logic.getAvailablePatterns().getFirst();
            helper.assertTrue(logic.pushBatch(restored, counters(input), 2) == 0, "wireless dispatch after reload");
            var drops = new ArrayList<ItemStack>();
            logic.addDrops(drops);
            helper.assertTrue(count(drops, Items.DIAMOND) == 5 && count(drops, Items.BUCKET) == 5,
                    "both batches and their remainders are retained exactly once");
            helper.succeed();
        });
    }

    public static void partialInsertionRetainsEveryPortAndReloads(GameTestHelper helper) {
        var input = new PendingBatchInputs();
        var a = new PendingBatchInputs.Delivery(id("ae2ltpp:mekmm"), id("minecraft:overworld"), new BlockPos(1,2,3), Direction.NORTH, id("minecraft:stone"), stack(Items.IRON_INGOT,16));
        var b = new PendingBatchInputs.Delivery(a.adapter(), a.dimension(), new BlockPos(3,2,1), Direction.SOUTH, a.block(), stack(Items.GOLD_INGOT,32));
        input.adopt(List.of(a,b));
        input.deliver(d -> d.stack().what().equals(a.stack().what()) ? 5 : 0);
        helper.assertTrue(input.snapshot().get(0).stack().amount() == 11 && input.snapshot().get(1).stack().amount() == 32,
                "partial first port retains its remainder and the entire unaccepted second port");
        var recovered = new PendingBatchInputs();
        recovered.readFromNBT(input.writeToNBT(helper.getLevel().registryAccess()), helper.getLevel().registryAccess());
        helper.assertTrue(recovered.snapshot().equals(input.snapshot()), "pending positions/faces/keys/amounts survive NBT");
        long[] delivered = {5};
        recovered.deliver(d -> { delivered[0] += d.stack().amount(); return d.stack().amount(); });
        helper.assertTrue(!recovered.hasPending() && delivered[0] == 48, "retry delivers exactly 48 total inputs");
        recovered.deliver(d -> { throw new AssertionError("completed batch must not replay"); });
        System.out.println("PP_BATCH_INPUTS_PASS partial=5 remaining=11+32 reload=exact total=48");
        helper.succeed();
    }

    public static void thunderboltDispatchesOrdinaryPpAsOneBatch(GameTestHelper helper) {
        runCpuBatch(helper, false);
    }

    public static void laterLaneFailureDoesNotRefundAcceptedCopies(GameTestHelper helper) {
        runCpuBatch(helper, true);
    }

    private static void runCpuBatch(GameTestHelper helper, boolean injectFailure) {
        var pos = helper.absolutePos(new BlockPos(2,2,2));
        var level = helper.getLevel();
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(pos.east(), BuiltInRegistries.BLOCK.get(id("extendedcrafting:basic_table")).orElseThrow().value().defaultBlockState());
        var be = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        be.getAdapterInv().setItemDirect(0, PPItems.EC_BASIC_ADAPTER.toStack());
        var logic = (PackagedPatternProviderLogic) be.getLogic();
        logic.getPatternInv().setItemDirect(0, PatternDetailsHelper.encodeProcessingPattern(
                List.of(stack(Items.MILK_BUCKET,1),stack(Items.IRON_INGOT,1)), List.of(stack(Items.DIAMOND,1))));
        helper.runAfterDelay(50, () -> {
            var pattern = logic.getAvailablePatterns().getFirst();
            var failureReached = injectFailure ? installFailingSecondLane(logic, level, pos, pattern) : null;
            var tasks = new java.util.HashMap<IPatternDetails,long[]>();
            long[] remaining = {70}; tasks.put(pattern, remaining);
            var waiting = new appeng.crafting.inv.ListCraftingInventory(key -> {});
            var inventory = new appeng.crafting.inv.ListCraftingInventory(key -> {});
            inventory.insert(AEItemKey.of(Items.MILK_BUCKET),70,appeng.api.config.Actionable.MODULATE);
            inventory.insert(AEItemKey.of(Items.IRON_INGOT),70,appeng.api.config.Actionable.MODULATE);
            var job = new com.moakiee.thunderbolt.core.crafting.batch.DefaultBatchJobView(level,
                    java.util.UUID.randomUUID(),tasks,waiting, t -> ((long[])t)[0], (t,n) -> ((long[])t)[0]=n,
                    new Object(), (tracker,count,type) -> {});
            var grid = logic.getGrid();
            var result = com.moakiee.thunderbolt.core.crafting.batch.BatchExecutor.runBatchOnly(1,
                    com.moakiee.thunderbolt.core.crafting.batch.BatchCpuAccounting.Mode.SUCCESSFUL_DISPATCH,
                    (appeng.me.service.CraftingService)grid.getCraftingService(),grid.getEnergyService(),job,inventory,
                    new java.util.HashMap<>(),be::saveChanges);
            long accepted = injectFailure ? 64 : 70;
            long leftover = 70 - accepted;
            helper.assertTrue(result.dispatchedCopies() == accepted && result.consumedCpuOps() == 1, "Thunderbolt batches the available copies in one CPU operation");
            helper.assertTrue(remaining[0] == leftover && inventory.list.get(AEItemKey.of(Items.MILK_BUCKET)) == leftover
                    && inventory.list.get(AEItemKey.of(Items.IRON_INGOT)) == leftover, "CPU keeps exact leftover task and material quantities");
            helper.assertTrue(waiting.list.get(AEItemKey.of(Items.DIAMOND)) == accepted, "CPU registers exactly the accepted outputs");
            if (injectFailure) helper.assertTrue(failureReached.get(), "the second lane actually threw after the first lane accepted its batch");
            System.out.println((injectFailure ? "PP_BATCH_CPU_FAILURE_PASS" : "PP_BATCH_CPU_PASS")
                    + " dispatches=1 copies=" + accepted + " remaining=" + leftover + " waiting=" + accepted);
            helper.succeed();
        });
    }

    private static java.util.concurrent.atomic.AtomicBoolean installFailingSecondLane(PackagedPatternProviderLogic logic,
            net.minecraft.server.level.ServerLevel level, BlockPos pos, IPatternDetails pattern) {
        // Keep a real EC lane first, then inject an adapter failure after that lane owns 64 outputs.
        // This exercises Thunderbolt's actual refund boundary, rather than only the provider return value.
        var ec = new com.moakiee.ae2lt.packaged.logic.multiblock.ec.ExtendedCraftingTableAdapter();
        var ecBinding = ec.bind(level, pos.east(), pattern);
        var type = com.moakiee.ae2lt.packaged.logic.multiblock.LinearVirtualCraftingAdapter.class;
        // Keep this failure-boundary fixture bounded so the second lane is reached.
        var boundedEc = (com.moakiee.ae2lt.packaged.logic.multiblock.LinearVirtualCraftingAdapter)
                java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                        (proxy, method, args) -> method.invoke(ec, args));
        var failureReached = new java.util.concurrent.atomic.AtomicBoolean();
        var broken = (com.moakiee.ae2lt.packaged.logic.multiblock.LinearVirtualCraftingAdapter)
                java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
                    if (method.getName().equals("recognizesMain")) return true;
                    if (method.getName().equals("planVirtualWithBinding")) {
                        failureReached.set(true);
                        throw new IllegalStateException("injected second-lane failure");
                    }
                    throw new AssertionError("unexpected adapter call: " + method.getName());
                });
        var candidates = List.of(
                new com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate(
                        new com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey.FaceLane(Direction.EAST),
                        boundedEc, ecBinding.handle(), com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode.VIRTUAL),
                new com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate(
                        new com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey.FaceLane(Direction.UP),
                        broken, new Object(), com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode.VIRTUAL));
        try {
            var field = PackagedPatternProviderLogic.class.getDeclaredField("bindingTable");
            field.setAccessible(true);
            var table = (com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBindingTable)field.get(logic);
            table.put(pattern, new com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding(candidates, level.getGameTime()));
        } catch (ReflectiveOperationException failure) { throw new RuntimeException(failure); }
        return failureReached;
    }

    private static Identifier id(String id) { return Identifier.parse(id); }
    static void ecCrafterGrids(GameTestHelper helper) {
        var level = helper.getLevel();
        Object previousBinding = null;
        for (var kind : List.of("ender", "flux")) {
            var pos = helper.absolutePos(new BlockPos(kind.equals("ender") ? 3 : 5, 2, 3));
            var block = BuiltInRegistries.BLOCK.getOptional(id("extendedcrafting:" + kind + "_crafter")).orElseThrow();
            level.setBlockAndUpdate(pos, block.defaultBlockState());
            var adapter = MultiblockAdapterRegistry.find(level, pos, level.getBlockEntity(pos));
            var ring = kind.equals("ender") ? Items.ENDER_EYE : Items.GOLD_INGOT;
            var inputs = List.of(stack(ring, 4), stack(Items.NETHER_STAR, 1));
            var star = BuiltInRegistries.ITEM.getOptional(id("extendedcrafting:" + kind + "_star")).orElseThrow();
            var encoded = PatternDetailsHelper.encodeProcessingPattern(inputs, List.of(stack(star, 1)));
            var pattern = PatternDetailsHelper.decodePattern(encoded, level);
            var binding = adapter.bind(level, pos, pattern);
            helper.assertTrue(binding != null && adapter.canDispatch(level, pos, binding.handle()), kind + " binding");
            if (previousBinding != null) {
                helper.assertTrue(!adapter.canDispatch(level, pos, previousBinding), "reject other crafter binding");
            }
            previousBinding = binding.handle();
            var plan = adapter.planWithBinding(level, pos, pattern, counters(inputs), binding.handle(), null);
            var retained = new ArrayList<GenericStack>();
            helper.assertTrue(plan != null && DispatchExecutor.execute(plan, null, retained::addAll).success()
                    && retained.isEmpty(), kind + " dispatch");
            var inventory = CucumberInventoryAccess.get(level.getBlockEntity(pos));
            for (int slot = 0; slot < 9; slot++) {
                var actual = inventory.getStackInSlot(slot);
                var expected = slot == 4 ? Items.NETHER_STAR : ring;
                boolean corner = slot != 4 && slot % 2 == 0;
                helper.assertTrue(corner ? actual.isEmpty() : actual.is(expected) && actual.getCount() == 1,
                        kind + " grid slot " + slot);
            }
        }
        helper.succeed();
    }

    private static GenericStack stack(net.minecraft.world.item.Item item, long amount) { return new GenericStack(AEItemKey.of(item),amount); }
    private static KeyCounter[] counters(List<GenericStack> stacks) {
        var result = new KeyCounter[stacks.size()];
        for (int i=0;i<result.length;i++) { result[i]=new KeyCounter(); result[i].add(stacks.get(i).what(),stacks.get(i).amount()); }
        return result;
    }
    private static int count(List<ItemStack> stacks, net.minecraft.world.item.Item item) { return stacks.stream().filter(s -> s.is(item)).mapToInt(ItemStack::getCount).sum(); }
}
