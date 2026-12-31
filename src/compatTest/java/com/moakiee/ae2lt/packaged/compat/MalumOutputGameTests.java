package com.moakiee.ae2lt.packaged.compat;

import static com.moakiee.ae2lt.packaged.compat.CompatTestSupport.*;

import appeng.api.stacks.AEItemKey;
import appeng.api.stacks.GenericStack;
import com.moakiee.ae2lt.packaged.blockentity.PackagedPatternProviderBlockEntity;
import com.moakiee.ae2lt.packaged.logic.multiblock.DispatchExecutor;
import com.moakiee.ae2lt.packaged.logic.multiblock.MultiblockAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.malum.MalumSpiritFocusingAdapter;
import com.moakiee.ae2lt.packaged.logic.multiblock.malum.MalumSpiritInfusionAdapter;
import com.moakiee.ae2lt.packaged.patternprovider.AllowedOutputFilter;
import com.moakiee.ae2lt.packaged.patternprovider.StablePatternProviderBlockEntity.ReturnMode;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("ae2ltpp")
@PrefixGameTestTemplate(false)
public final class MalumOutputGameTests {
    @GameTest(template = "mek_routing_test", timeoutTicks = 120)
    public static void acceleratedAltarKeepsNativeDrops(GameTestHelper h) {
        var pos = h.absolutePos(CENTER);
        place(h, pos, "malum:spirit_altar");
        place(h, pos.east(2), "malum:runewood_item_pedestal");
        verify(h, pos, new MalumSpiritInfusionAdapter(),
                List.of(item("minecraft:iron_ingot", 1), item("malum:refined_soulstone", 4),
                        item("malum:wicked_spirit", 3), item("malum:earthen_spirit", 1), item("malum:arcane_spirit", 1)),
                item("malum:soul_stained_steel_ingot", 1));
    }

    @GameTest(template = "mek_routing_test", timeoutTicks = 120)
    public static void acceleratedCrucibleKeepsNativeDrops(GameTestHelper h) {
        var pos = h.absolutePos(CENTER);
        place(h, pos, "malum:spirit_crucible");
        place(h, pos.above(), "malum:spirit_crucible_component");
        verify(h, pos, new MalumSpiritFocusingAdapter(), List.of(item("malum:alchemical_impetus", 1),
                item("malum:infernal_spirit", 2), item("malum:arcane_spirit", 2)), item("malum:blazing_quartz", 4));
    }

    private static void verify(GameTestHelper h, BlockPos pos, MultiblockAdapter adapter,
            List<GenericStack> inputs, GenericStack expected) {
        var level = h.getLevel();
        var provider = (PackagedPatternProviderBlockEntity) place(h, pos.west(2), "ae2ltpp:packaged_pattern_provider");
        provider.setReturnMode(ReturnMode.AUTO);
        var pattern = pattern(h, inputs, expected);
        var binding = bind(h, pos, adapter, pattern);

        h.runAfterDelay(10, () -> {
            var plan = adapter.planWithBinding(level, pos, pattern, counters(inputs), binding.handle(), null, provider);
            h.assertTrue(plan != null && DispatchExecutor.execute(plan, null, stack -> {
                throw new AssertionError("Inputs must all be delivered");
            }).success(), "Provider dispatches the native recipe");

            var key = (AEItemKey) expected.what();
            var decoy = new ItemEntity(level, pos.getX() + 0.5, pos.getY() + 1.4, pos.getZ() + 0.5,
                    key.toStack(1), 0, 0, 0);
            decoy.setNoGravity(true);
            h.assertTrue(level.addFreshEntity(decoy), "Same-item manual drop remains in the world");

            var observed = new java.util.ArrayList<ItemEntity>();
            Consumer<EntityJoinLevelEvent> listener = event -> {
                if (event.getLevel() == level && event.getEntity() instanceof ItemEntity item
                        && item.blockPosition().equals(pos.above()) && key.equals(AEItemKey.of(item.getItem()))) {
                    item.setDeltaMovement(new Vec3(3, 0, 0));
                    observed.add(item);
                }
            };
            NeoForge.EVENT_BUS.addListener(listener);
            try {
                for (int i = 0; i < 1024 && observed.isEmpty(); i++) tickBlockEntity(h, pos);
            } finally {
                NeoForge.EVENT_BUS.unregister(listener);
            }
            h.assertTrue(!observed.isEmpty(), "Extra native ticks complete the recipe");

            h.runAfterDelay(10, () -> {
                var filter = new AllowedOutputFilter();
                filter.allowStrict(key);
                long nativeAmount = observed.stream().mapToLong(entity -> entity.getItem().getCount()).sum();
                h.assertTrue(nativeAmount >= expected.amount(), "The native recipe emitted its result");
                long recovered = adapter.extractOutputs(level, pos, filter, null, provider).stream()
                        .filter(stack -> stack.what().equals(key)).mapToLong(GenericStack::amount).sum();
                h.assertTrue(recovered == nativeAmount, "All native output reaches the provider once");
                h.assertTrue(adapter.extractOutputs(level, pos, filter, null, provider).isEmpty(), "Second collection is empty");
                h.assertTrue(decoy.isAlive() && level.getEntity(decoy.getUUID()) == decoy, "Manual drop is untouched");
                h.succeed();
            });
        });
    }

    @SuppressWarnings("unchecked")
    private static void tickBlockEntity(GameTestHelper h, BlockPos pos) {
        var level = h.getLevel();
        var state = level.getBlockState(pos);
        var machine = level.getBlockEntity(pos);
        var type = (net.minecraft.world.level.block.entity.BlockEntityType<net.minecraft.world.level.block.entity.BlockEntity>)
                machine.getType();
        var ticker = state.getTicker(level, type);
        h.assertTrue(ticker != null, "Machine has a native server ticker");
        ticker.tick(level, pos, state, machine);
    }
}
