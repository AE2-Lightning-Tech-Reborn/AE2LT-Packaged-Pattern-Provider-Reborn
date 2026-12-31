package com.moakiee.ae2lt.packaged.logic;

import java.util.ArrayList;
import java.util.List;
import appeng.api.config.Actionable;
import com.moakiee.ae2lt.packaged.logic.multiblock.ControllerRouting;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchPlan;
import com.moakiee.ae2lt.packaged.logic.multiblock.InsertionStrategy;
import com.moakiee.ae2lt.packaged.logic.multiblock.LinearVirtualCraftingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.TargetSlot;
import com.moakiee.ae2lt.packaged.logic.multiblock.VirtualCraftingResult;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BindingMode;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneCandidate;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.LaneKey;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBinding;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PatternBindingTable;
import com.moakiee.ae2lt.packaged.logic.multiblock.mekmm.MekanismMoreMachinesAdapter;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ReturnMode;
import appeng.api.config.LockCraftingMode;
import appeng.api.config.Settings;
import appeng.api.config.YesNo;
import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import appeng.api.stacks.KeyCounter;
import appeng.core.definitions.AEBlocks;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.registry.PPBlocks;
import com.moakiee.ae2lt.packaged.registry.PPItems;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.BatchCopies;
import com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingBatchInputs;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("ae2ltpp")
@PrefixGameTestTemplate(false)
public final class BatchProviderGameTests {
    @GameTest(template = "mek_routing_test", timeoutTicks = 160)
    public static void ecBatchPreservesRemaindersAndSurvivesReload(GameTestHelper helper) {
        var pos = helper.absolutePos(new BlockPos(2,2,2));
        var level = helper.getLevel();
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(pos.east(), BuiltInRegistries.BLOCK.get(id("extendedcrafting:basic_table")).defaultBlockState());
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
            logic.writeToNBT(saved, level.registryAccess());
            var before = new ArrayList<ItemStack>(); logic.addDrops(before);
            helper.assertTrue(count(before, Items.DIAMOND) == 71 && count(before, Items.BUCKET) == 71,
                    "all batch products and per-copy bucket remainders are owned before flush");
            logic.clearContent();
            logic.readFromNBT(saved, level.registryAccess());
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

    @GameTest(template = "mek_routing_test")
    public static void independentPortsAreDistinctByDimensionAndBlock(GameTestHelper helper) {
        var level = helper.getLevel();
        var other = level.getServer().getLevel(Level.NETHER);
        helper.assertTrue(other != null && other != level, "requires two server dimensions");
        var adapter = new MekanismMoreMachinesAdapter();
        var input = List.of(stack(Items.IRON_INGOT, 1));
        var pos = new BlockPos(0, 64, 0);
        var a = new TargetSlot(level, pos, Direction.UP, input, InsertionStrategy.CUSTOM);
        var anotherFace = new TargetSlot(level, pos, Direction.SOUTH, input, InsertionStrategy.CUSTOM);
        var b = new TargetSlot(level, pos.east(), Direction.UP, input, InsertionStrategy.CUSTOM);
        var remote = new TargetSlot(other, pos, Direction.UP, input, InsertionStrategy.CUSTOM);

        helper.assertTrue(PendingBatchInputs.prepare(new DispatchPlan(List.of(a), null), adapter).size() == 1,
                "one port needs no duplicate lookup");
        helper.assertTrue(PendingBatchInputs.prepare(new DispatchPlan(List.of(a, anotherFace), null), adapter).isEmpty(),
                "a second side of the same tank is not independent");
        helper.assertTrue(PendingBatchInputs.prepare(new DispatchPlan(List.of(a, remote), null), adapter).size() == 2,
                "equal coordinates in different dimensions are independent");
        var ports = PendingBatchInputs.prepare(new DispatchPlan(List.of(a, b, remote), null), adapter);
        helper.assertTrue(ports.size() == 3 && ports.get(1).pos().equals(pos.east())
                        && ports.getLast().dimension().equals(other.dimension().location()),
                "the indexed path preserves port order across dimensions");
        helper.assertTrue(PendingBatchInputs.prepare(new DispatchPlan(List.of(b, a, anotherFace), null), adapter).isEmpty(),
                "a duplicate in the middle of a larger plan is rejected");
        System.out.println("PP_PORT_DEDUP_PASS one=1 independent=2,3 repeated=0,0");
        helper.succeed();
    }

    @GameTest(template = "mek_routing_test")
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

    @GameTest(template = "mek_routing_test", timeoutTicks = 160)
    public static void thunderboltDispatchesOrdinaryPpAsOneBatch(GameTestHelper helper) {
        runCpuBatch(helper, false);
    }

    @GameTest(template = "mek_routing_test", timeoutTicks = 160)
    public static void laterLaneFailureDoesNotRefundAcceptedCopies(GameTestHelper helper) {
        runCpuBatch(helper, true);
    }

    private static void runCpuBatch(GameTestHelper helper, boolean injectFailure) {
        var pos = helper.absolutePos(new BlockPos(2,2,2));
        var level = helper.getLevel();
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(pos.east(), BuiltInRegistries.BLOCK.get(id("extendedcrafting:basic_table")).defaultBlockState());
        var be = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        be.getAdapterInv().setItemDirect(0, PPItems.EC_BASIC_ADAPTER.toStack());
        var logic = (PackagedPatternProviderLogic) be.getLogic();
        logic.getPatternInv().setItemDirect(0, PatternDetailsHelper.encodeProcessingPattern(
                List.of(stack(Items.MILK_BUCKET,1),stack(Items.IRON_INGOT,1)), List.of(stack(Items.DIAMOND,1))));
        helper.runAfterDelay(50, () -> {
            var pattern = logic.getAvailablePatterns().getFirst();
            // The first binding lookup observes the recipe snapshot and invalidates old bindings.
            // Perform that lookup before installing the two test lanes, or EC accepts all 70 copies.
            if (injectFailure) {
                helper.assertTrue(logic.getBatchCapacity(pattern) == Long.MAX_VALUE, "EC lane not ready");
            }
            var failureReached = injectFailure ? installFailingSecondLane(logic, level, pos, pattern) : null;
            if (injectFailure) {
                helper.assertTrue(logic.getBatchCapacity(pattern) == 128, "expected two bounded test lanes");
            }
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
            helper.assertTrue(result.dispatchedCopies() == accepted && result.consumedCpuOps() == 1,
                    "Expected " + accepted + " copies in one operation, got " + result
                            + ", second lane reached=" + (failureReached != null && failureReached.get()));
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
        installBinding(logic, pattern, candidates, level.getGameTime());
        return failureReached;
    }

    @GameTest(template = "mek_routing_test", timeoutTicks = 160)
    public static void nativeMekTanksLimitBatchWithoutConsumingTemplate(GameTestHelper helper) {
        var level = helper.getLevel();
        var main = helper.absolutePos(new BlockPos(5,2,5));
        var pos = main.north();
        level.setBlockAndUpdate(main,BuiltInRegistries.BLOCK.get(id("mekmm:large_chemical_infuser")).defaultBlockState());
        level.setBlockAndUpdate(pos,PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.north(),AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        var be = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        be.getAdapterInv().setItemDirect(0,PPItems.MEKMM_ADAPTER.toStack());
        var logic = (PackagedPatternProviderLogic) be.getLogic();
        var oxygen = new GenericStack(me.ramidzkh.mekae2.ae2.MekanismKey.of(mekanism.common.registries.MekanismChemicals.OXYGEN.asStack(32)),32);
        var chlorine = new GenericStack(me.ramidzkh.mekae2.ae2.MekanismKey.of(mekanism.common.registries.MekanismChemicals.CHLORINE.asStack(32)),32);
        var acid = new GenericStack(me.ramidzkh.mekae2.ae2.MekanismKey.of(mekanism.common.registries.MekanismChemicals.SULFURIC_ACID.asStack(64)),64);
        // Intentionally reverse the two inputs: the existing recipe binding must still choose the right ports.
        logic.getPatternInv().setItemDirect(0,PatternDetailsHelper.encodeProcessingPattern(List.of(chlorine,oxygen),List.of(acid)));
        var pattern = logic.getAvailablePatterns().getFirst();
        var adapter = new MekanismMoreMachinesAdapter();
        var binding = adapter.bind(level,main,pattern);
        helper.assertTrue(binding != null,"Mek native recipe binds before preparing its ports");
        var template = counters(List.of(chlorine,oxygen));
        var plan = adapter.planWithBinding(level,main,pattern,template,binding.handle(),null);
        for (var port : plan.targets()) {
            level.setBlockAndUpdate(port.pos(),BuiltInRegistries.BLOCK.get(id("mekanism:bounding_block")).defaultBlockState());
            ((mekanism.common.tile.TileEntityBoundingBlock)level.getBlockEntity(port.pos())).setMainLocation(main,false);
        }
        helper.runAfterDelay(50, () -> {
            try {
                var machine = level.getBlockEntity(main);
                var left = (mekanism.api.chemical.IChemicalTank)machine.getClass().getField("leftTank").get(machine);
                var right = (mekanism.api.chemical.IChemicalTank)machine.getClass().getField("rightTank").get(machine);
                left.setStack(mekanism.common.registries.MekanismChemicals.OXYGEN.asStack(left.getCapacity()-96));
                right.setStack(mekanism.common.registries.MekanismChemicals.CHLORINE.asStack(right.getCapacity()-160));
                ((mekanism.common.tile.base.TileEntityMekanism) machine).setActive(true);
                helper.assertTrue(((mekanism.common.tile.base.TileEntityMekanism) machine).getActive(), "machine is active during dispatch");
                long leftBefore=left.getStored(), rightBefore=right.getStored();
                helper.assertTrue(logic.getBatchCapacity(pattern)>1,"Mek lane advertises batch dispatch");
                long remaining=logic.pushBatch(pattern,template,8);
                helper.assertTrue(remaining==5,"tightest native tank accepts three copies and returns five: "+remaining);
                helper.assertTrue(left.getStored()-leftBefore==96 && right.getStored()-rightBefore==96,"native chemical ports receive equal three-copy quantities");
                helper.assertTrue(template[0].get(chlorine.what())==32 && template[1].get(oxygen.what())==32,"Mek borrowed template is unchanged");
                helper.assertTrue(logic.pushBatch(pattern,template,8)==8,"full input tank rejects further copies without consuming anything");
                left.setStack(mekanism.common.registries.MekanismChemicals.OXYGEN.asStack(left.getCapacity()-96));
                helper.assertTrue(!logic.pushPattern(pattern,template), "single path shares same-tick failed batch suppression");
                helper.runAfterDelay(1, () -> {
                    ((mekanism.common.tile.base.TileEntityMekanism) machine).setActive(true);
                    helper.assertTrue(logic.pushPattern(pattern,template), "single dispatch recovers on the next tick while active");
                    helper.assertTrue(left.getStored()==left.getCapacity()-64, "single delivery inserts exactly one copy");
                    logic.getConfigManager().putSetting(Settings.BLOCKING_MODE, YesNo.YES);
                    helper.assertTrue(!logic.pushPattern(pattern,template), "blocking mode still waits for existing inputs");
                    System.out.println("PP_BATCH_MEK_PASS active=true retry=next_tick single=exact blocking=respected");
                    helper.succeed();
                });
            } catch (ReflectiveOperationException exception) {throw new RuntimeException(exception);}
        });
    }

    @GameTest(template = "mek_routing_test", timeoutTicks = 120)
    public static void mixedLanesKeepPhysicalOrderAndOwnVirtualReceipts(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(3, 2, 3));
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        var be = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        be.setReturnMode(ReturnMode.AUTO);
        var logic = (PackagedPatternProviderLogic) be.getLogic();
        var input = List.of(stack(Items.IRON_INGOT, 1));
        var output = List.of(stack(Items.DIAMOND, 1));
        logic.getPatternInv().setItemDirect(0, PatternDetailsHelper.encodeProcessingPattern(input, output));
        helper.runAfterDelay(45, () -> {
            var pattern = logic.getAvailablePatterns().getFirst();
            logic.getBatchCapacity(pattern); // initialize recipe snapshot before injecting the lane mix
            class Machine {
                int mode;
                int rejected;
                int lookups;
                int cues;
                int effects;
                boolean virtual;
                final List<BlockPos> deliveries = new ArrayList<>();

                final ControllerRouting grouped = adapter(ControllerRouting.class, (p, method, args) -> {
                    var port = (BlockPos) args[1];
                    return switch (method.getName()) {
                        case "recognizesMain" -> true;
                        case "controllerPosition" -> {
                            lookups++;
                            yield pos;
                        }
                        case "dispatchMode" -> mode;
                        case "canDispatch" -> {
                            if (mode == 0) rejected++;
                            yield mode != 0;
                        }
                        case "containsPatternInput" -> false;
                        case "planWithBinding" -> new DispatchPlan(List.of(new TargetSlot(
                                level, port, Direction.UP, input, InsertionStrategy.CUSTOM, (stack, action) -> {
                                    if (action == Actionable.MODULATE) deliveries.add(port);
                                    return stack.amount();
                                })), null);
                        default -> throw new AssertionError(method.getName());
                    };
                });
                final LinearVirtualCraftingAdapter instant = adapter(LinearVirtualCraftingAdapter.class,
                        (p, method, args) -> switch (method.getName()) {
                            case "recognizesMain" -> true;
                            case "planVirtualWithBinding" -> virtual ? new VirtualCraftingResult(output) : null;
                            case "flushSoundId" -> {
                                cues++;
                                throw new IllegalStateException("injected sound lookup failure");
                            }
                            case "onVirtualBatchFlush" -> {
                                effects++;
                                throw new IllegalStateException("injected arrival effect failure");
                            }
                            default -> throw new AssertionError(method.getName());
                        });
            }
            var machine = new Machine();
            var candidates = List.of(
                    new LaneCandidate(new LaneKey.FaceLane(Direction.DOWN), machine.instant, 0, BindingMode.VIRTUAL),
                    new LaneCandidate(new LaneKey.FaceLane(Direction.NORTH), machine.grouped, 1, BindingMode.REAL),
                    new LaneCandidate(new LaneKey.FaceLane(Direction.UP), machine.instant, 2, BindingMode.VIRTUAL),
                    new LaneCandidate(new LaneKey.FaceLane(Direction.EAST), machine.grouped, 3, BindingMode.REAL),
                    new LaneCandidate(new LaneKey.FaceLane(Direction.SOUTH), machine.grouped, 4, BindingMode.REAL));
            installBinding(logic, pattern, candidates, level.getGameTime());
            helper.assertTrue(!logic.pushPattern(pattern, counters(input)) && machine.rejected == 1,
                    "three ports on the same controller share one failed attempt");
            machine.mode++;
            int before = machine.lookups;
            for (int craft = 0; craft < 5; craft++) {
                helper.assertTrue(logic.pushPattern(pattern, counters(input)), "changed mode must be immediately eligible");
            }
            helper.assertTrue(machine.deliveries.equals(List.of(pos.north(), pos.east(), pos.south(), pos.north(), pos.east()))
                    && machine.lookups == before + 5, "rotate real lanes only, and never look up a controller after commit");
            machine.virtual = true;
            helper.assertTrue(logic.pushPattern(pattern, counters(input)) && logic.pushBatch(pattern, counters(input), 100) == 0,
                    "a broken arrival sound cannot reject a craft or consume the next lane's quota");
            var drops = new ArrayList<ItemStack>();
            logic.addDrops(drops);
            helper.assertTrue(count(drops, Items.DIAMOND) == 101 && machine.deliveries.size() == 5
                    && machine.cues == 3, "one single + 63 + 37, without a physical duplicate");
            // Force an immediate flush, then a second receipt to check that a failed cue isn't replayed.
            var access = logic.new DispatchAccess();
            access.collect(List.of(stack(Items.GOLD_INGOT, 1)));
            access.collect(List.of(stack(Items.GOLD_INGOT, 1)));
            helper.assertTrue(machine.effects == 1, "failed arrival effect must be consumed once");
            System.out.println("PP_MIXED_ROUTING_PASS real=5 groupedRejects=1 virtual=101 effects=1");
            helper.succeed();
        });
    }

    @GameTest(template = "mek_routing_test", timeoutTicks = 120)
    public static void synchronousResetDuringControllerPollDoesNotResurrectTargets(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(3, 2, 3));
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        var be = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        be.setReturnMode(ReturnMode.AUTO);
        var logic = (PackagedPatternProviderLogic) be.getLogic();
        helper.runAfterDelay(45, () -> {
            var dispatch = new ControllerDispatch(logic.new DispatchAccess());
            var filter = new AllowedOutputFilter();
            filter.allowStrict(AEItemKey.of(Items.DIAMOND));
            int[] calls = {0};
            var adapter = adapter(ControllerRouting.class, (p, method, args) -> switch (method.getName()) {
                case "controllerPosition" -> args[1];
                case "extractOutputs" -> {
                    if (++calls[0] <= 2) yield List.of();
                    dispatch.reset(); // model a synchronous neighbor update while extracting
                    yield List.of(stack(Items.DIAMOND, 3));
                }
                default -> throw new AssertionError(method.getName());
            });
            long tick = level.getGameTime();
            var seen = new java.util.HashSet<ControllerDispatch.Target>();
            for (var port : List.of(pos.north(), pos.east(), pos.north())) {
                dispatch.discover(adapter, level, port, filter, tick, seen);
            }
            helper.assertTrue(calls[0] == 2 && dispatch.nextPollTick() == tick + 1, "two unique targets are due");
            dispatch.pollDue(level, filter, tick + 1);
            dispatch.pollDue(level, filter, tick + 2);
            helper.assertTrue(calls[0] == 3 && dispatch.nextPollTick() == Long.MAX_VALUE,
                    "reset cancels stale polls and cannot restore the removed deadline");
            helper.assertTrue(stack(Items.DIAMOND, 3).equals(logic.getInternalReturnInv().getStack(0)),
                    "the interrupted poll still owns the confirmed receipt exactly once");
            System.out.println("PP_CONTROLLER_RESET_PASS unique=2 extracted=3 stale=0");
            helper.succeed();
        });
    }

    @GameTest(template = "mek_routing_test", timeoutTicks = 140)
    public static void removalDuringReceiptConservesExactMaterialsAcrossFullPartialZeroAndOutputs(GameTestHelper helper) {
        var level = helper.getLevel();
        var base = helper.absolutePos(new BlockPos(2, 2, 2));
        long[] receipts = {9L, 4L, 0L};
        for (int i = 0; i < receipts.length; i++) {
            var pos = base.east(i * 3);
            level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
            level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        }
        var outputPos = base.south(3);
        level.setBlockAndUpdate(outputPos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(outputPos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        helper.runAfterDelay(45, () -> {
            try {
                var inputField = PackagedPatternProviderLogic.class.getDeclaredField("pendingBatchInputs");
                inputField.setAccessible(true);
                var outputField = PackagedPatternProviderLogic.class.getDeclaredField("pendingOutputs");
                outputField.setAccessible(true);
                var id = id("test:port");
                for (int i = 0; i < receipts.length; i++) {
                    long accepted = receipts[i];
                    var pos = base.east(i * 3);
                    var be = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
                    var logic = (PackagedPatternProviderLogic) be.getLogic();
                    var pending = (PendingBatchInputs) inputField.get(logic);
                    pending.adopt(List.of(
                            new PendingBatchInputs.Delivery(id, id, pos.above(), Direction.UP, id, stack(Items.IRON_INGOT, 9)),
                            new PendingBatchInputs.Delivery(id, id, pos.above(2), Direction.UP, id, stack(Items.GOLD_INGOT, 5))));
                    int[] visited = {0};
                    pending.deliver(d -> {
                        visited[0]++;
                        var tag = new CompoundTag();
                        logic.writeToNBT(tag, level.registryAccess());
                        helper.assertTrue(tag.getList("ae2ltpp_batch_inputs", net.minecraft.nbt.Tag.TAG_COMPOUND).size() == 1,
                                "NBT during callback must exclude in-flight input");
                        level.destroyBlock(pos, true);
                        return accepted;
                    });
                    var drops = worldDrops(level, pos);
                    long droppedIron = count(drops, Items.IRON_INGOT)
                            + com.moakiee.ae2lt.packaged.item.OverflowParcelItem.storedItemAmount(drops, Items.IRON_INGOT);
                    long droppedGold = count(drops, Items.GOLD_INGOT)
                            + com.moakiee.ae2lt.packaged.item.OverflowParcelItem.storedItemAmount(drops, Items.GOLD_INGOT);
                    helper.assertTrue(visited[0] == 1, "unvisited port must not run after removal");
                    helper.assertTrue(droppedIron == 9 - accepted,
                            "expected " + (9 - accepted) + " dropped iron for receipt " + accepted + ", got " + droppedIron);
                    helper.assertTrue(droppedGold == 5, "unvisited port must drop once, got " + droppedGold);
                    helper.assertTrue(!pending.hasPending() && pending.snapshot().isEmpty(), "queue must be empty");
                }

                // Pending output path: destroy provider inside delivery callback with partial receipt 4 of 9.
                var outBe = (PackagedPatternProviderBlockEntity) level.getBlockEntity(outputPos);
                var outLogic = (PackagedPatternProviderLogic) outBe.getLogic();
                var pendingOut = (com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingOutputBuffer) outputField.get(outLogic);
                pendingOut.enqueue(List.of(stack(Items.IRON_INGOT, 9), stack(Items.GOLD_INGOT, 5)));
                pendingOut.deliver(s -> {
                    var tag = new CompoundTag();
                    outLogic.writeToNBT(tag, level.registryAccess());
                    helper.assertTrue(tag.getList("ae2ltpp_pending_outputs", net.minecraft.nbt.Tag.TAG_COMPOUND).size() == 1,
                            "NBT during output callback must exclude in-flight output");
                    level.destroyBlock(outputPos, true);
                    return 4;
                });
                var outDrops = worldDrops(level, outputPos);
                long outIron = count(outDrops, Items.IRON_INGOT)
                        + com.moakiee.ae2lt.packaged.item.OverflowParcelItem.storedItemAmount(outDrops, Items.IRON_INGOT);
                long outGold = count(outDrops, Items.GOLD_INGOT)
                        + com.moakiee.ae2lt.packaged.item.OverflowParcelItem.storedItemAmount(outDrops, Items.GOLD_INGOT);
                helper.assertTrue(outIron == 5 && outGold == 5 && !pendingOut.hasPending(),
                        "output removal mismatch: iron=" + outIron + " gold=" + outGold);
                helper.succeed();
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });
    }

    @GameTest(template = "mek_routing_test", timeoutTicks = 140)
    public static void largeRemovalConserves100kAcrossStorageStatesAndReclaimsOnce(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        level.setBlockAndUpdate(pos, PPBlocks.PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        var be = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        var logic = (PackagedPatternProviderLogic) be.getLogic();
        helper.runAfterDelay(45, () -> {
            try {
                var outputField = PackagedPatternProviderLogic.class.getDeclaredField("pendingOutputs");
                outputField.setAccessible(true);
                var pending = (com.moakiee.ae2lt.packaged.logic.multiblock.binding.PendingOutputBuffer) outputField.get(logic);

                // 1) No storage: 100,000 iron conserved across bounded loose stacks + parcel.
                pending.enqueue(List.of(stack(Items.IRON_INGOT, 100_000)));
                var drops = new ArrayList<ItemStack>();
                logic.addDrops(drops);
                long loose = count(drops, Items.IRON_INGOT);
                long stored = com.moakiee.ae2lt.packaged.item.OverflowParcelItem.storedItemAmount(drops, Items.IRON_INGOT);
                helper.assertTrue(loose + stored == 100_000 && stored > 0 && drops.size() <= RemovalDropSettlement.MAX_LOOSE_STACKS + 2,
                        "no-storage conservation failed: loose=" + loose + " stored=" + stored + " stacks=" + drops.size());

                // Reclaim parcel into provider and verify double-reclaim yields 0.
                var parcel = drops.stream().filter(s -> s.getItem() instanceof com.moakiee.ae2lt.packaged.item.OverflowParcelItem)
                        .findFirst().orElseThrow();
                helper.assertTrue(com.moakiee.ae2lt.packaged.item.OverflowParcelItem.extractIntoProvider(parcel, logic),
                        "parcel should transfer into provider");
                helper.assertTrue(parcel.isEmpty(), "parcel must be consumed after transfer");
                helper.assertTrue(!com.moakiee.ae2lt.packaged.item.OverflowParcelItem.extractIntoProvider(parcel, logic),
                        "consumed parcel must never reclaim twice");
                long recoveredInPending = pending.snapshot().stream()
                        .filter(s -> s.what().equals(AEItemKey.of(Items.IRON_INGOT)))
                        .mapToLong(GenericStack::amount).sum();
                long recoveredInReturnInv = 0;
                var returnInv = logic.getInternalReturnInv();
                for (int slot = 0; slot < returnInv.size(); slot++) {
                    var s = returnInv.getStack(slot);
                    if (s != null && s.what().equals(AEItemKey.of(Items.IRON_INGOT))) {
                        recoveredInReturnInv += s.amount();
                    }
                }
                long recoveredTotal = recoveredInPending + recoveredInReturnInv;
                helper.assertTrue(recoveredTotal == stored,
                        "provider should hold exact reclaimed amount " + stored
                                + ", got pending=" + recoveredInPending + " returnInv=" + recoveredInReturnInv);
                logic.clearContent();

                // 2) Full storage: place ME Drive + Creative/256k storage cell so network takes all 100,000.
                var drivePos = pos.north();
                level.setBlockAndUpdate(drivePos, AEBlocks.DRIVE.block().defaultBlockState());
                var drive = (appeng.blockentity.storage.DriveBlockEntity) level.getBlockEntity(drivePos);
                drive.getInternalInventory().setItemDirect(0, appeng.core.definitions.AEItems.ITEM_CELL_256K.stack());
                helper.runAfterDelay(5, () -> {
                    pending.enqueue(List.of(stack(Items.IRON_INGOT, 100_000)));
                    var fullDrops = new ArrayList<ItemStack>();
                    logic.addDrops(fullDrops);
                    long netIron = logic.getGrid().getStorageService().getInventory()
                            .getAvailableStacks().get(AEItemKey.of(Items.IRON_INGOT));
                    long fullLoose = count(fullDrops, Items.IRON_INGOT);
                    long fullStored = com.moakiee.ae2lt.packaged.item.OverflowParcelItem.storedItemAmount(fullDrops, Items.IRON_INGOT);
                    helper.assertTrue(netIron == 100_000 && fullLoose == 0 && fullStored == 0,
                            "full-storage failed: net=" + netIron + " loose=" + fullLoose + " stored=" + fullStored);

                    // 3) Partial storage: fill remaining space in a 1k cell so only part enters network.
                    drive.getInternalInventory().setItemDirect(0, appeng.core.definitions.AEItems.ITEM_CELL_1K.stack());
                    helper.runAfterDelay(5, () -> {
                        pending.enqueue(List.of(stack(Items.IRON_INGOT, 100_000)));
                        var partDrops = new ArrayList<ItemStack>();
                        logic.addDrops(partDrops);
                        long partNet = logic.getGrid().getStorageService().getInventory()
                                .getAvailableStacks().get(AEItemKey.of(Items.IRON_INGOT));
                        long partLoose = count(partDrops, Items.IRON_INGOT);
                        long partStored = com.moakiee.ae2lt.packaged.item.OverflowParcelItem.storedItemAmount(partDrops, Items.IRON_INGOT);
                        helper.assertTrue(partNet > 0 && partNet < 100_000 && partNet + partLoose + partStored == 100_000,
                                "partial-storage failed: net=" + partNet + " loose=" + partLoose + " stored=" + partStored);
                        helper.assertTrue(partDrops.size() <= RemovalDropSettlement.MAX_LOOSE_STACKS + 2,
                                "partial-storage drops must remain bounded: " + partDrops.size());
                        helper.succeed();
                    });
                });
            } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
        });
    }

    @GameTest(template = "mek_routing_test", timeoutTicks = 180)
    public static void wirelessEcTableUpgradeRebindsWithoutManualReload(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        var dest = pos.east(4);
        level.setBlockAndUpdate(pos, PPBlocks.WIRELESS_PACKAGED_PATTERN_PROVIDER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), AEBlocks.CREATIVE_ENERGY_CELL.block().defaultBlockState());
        level.setBlockAndUpdate(dest, BuiltInRegistries.BLOCK.get(id("extendedcrafting:basic_table")).defaultBlockState());
        var be = (PackagedPatternProviderBlockEntity) level.getBlockEntity(pos);
        be.getAdapterInv().setItemDirect(0, PPItems.EC_ADVANCED_ADAPTER.toStack());
        var logic = (PackagedPatternProviderLogic) be.getLogic();
        var input = List.of(stack(Items.MILK_BUCKET, 1), stack(Items.IRON_INGOT, 1));
        logic.getPatternInv().setItemDirect(0, PatternDetailsHelper.encodeProcessingPattern(input, List.of(stack(Items.DIAMOND, 1))));
        helper.assertTrue(be.addOrUpdateConnection(level.dimension(), dest, Direction.WEST), "wireless link");
        helper.runAfterDelay(45, () -> {
            var pattern = logic.getAvailablePatterns().getFirst();
            helper.assertTrue(logic.pushBatch(pattern, counters(input), 3) == 0, "basic table accepts batch");
            // In-place upgrade from basic_table to advanced_table without reloading recipes.
            level.setBlockAndUpdate(dest, BuiltInRegistries.BLOCK.get(id("extendedcrafting:advanced_table")).defaultBlockState());
            helper.assertTrue(logic.getBatchCapacity(pattern) == Long.MAX_VALUE, "upgraded table reports capacity");
            helper.assertTrue(logic.pushBatch(pattern, counters(input), 3) == 0, "upgraded table accepts batch immediately");
            helper.assertTrue(logic.pushPattern(pattern, counters(input)), "upgraded table accepts single push immediately");
            // Invalid replacement drops capacity to 0 without thrashing.
            level.setBlockAndUpdate(dest, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            helper.assertTrue(logic.getBatchCapacity(pattern) == 0, "invalid replacement reports zero capacity");
            helper.assertTrue(logic.pushBatch(pattern, counters(input), 2) == 2, "invalid replacement rejects batch");
            helper.succeed();
        });
    }

    private static List<ItemStack> worldDrops(net.minecraft.server.level.ServerLevel level, BlockPos pos) {
        var box = new net.minecraft.world.phys.AABB(pos).inflate(1.0);
        var list = new ArrayList<ItemStack>();
        for (var entity : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box)) {
            list.add(entity.getItem().copy());
        }
        return list;
    }

    private static <T> T adapter(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }


    private static void installBinding(PackagedPatternProviderLogic logic, IPatternDetails pattern,
            List<LaneCandidate> candidates, long tick) {
        try {
            var field = PackagedPatternProviderLogic.class.getDeclaredField("bindingTable");
            field.setAccessible(true);
            var table = (PatternBindingTable) field.get(logic);
            table.put(pattern, new PatternBinding(candidates, tick));
        } catch (ReflectiveOperationException failure) { throw new RuntimeException(failure); }
    }

    private static ResourceLocation id(String id) { return ResourceLocation.parse(id); }
    private static GenericStack stack(net.minecraft.world.item.Item item, long amount) { return new GenericStack(AEItemKey.of(item),amount); }
    private static KeyCounter[] counters(List<GenericStack> stacks) {
        var result = new KeyCounter[stacks.size()];
        for (int i=0;i<result.length;i++) { result[i]=new KeyCounter(); result[i].add(stacks.get(i).what(),stacks.get(i).amount()); }
        return result;
    }
    private static int count(List<ItemStack> stacks, net.minecraft.world.item.Item item) { return stacks.stream().filter(s -> s.is(item)).mapToInt(ItemStack::getCount).sum(); }
}
